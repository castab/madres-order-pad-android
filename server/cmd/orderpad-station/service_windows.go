package main

import (
	"context"
	_ "embed"
	"errors"
	"fmt"
	"io/fs"
	"log/slog"
	"os"
	"os/exec"
	"path/filepath"
	"syscall"
	"time"
	"unsafe"

	"golang.org/x/sys/windows"
	"golang.org/x/sys/windows/svc"
	"golang.org/x/sys/windows/svc/mgr"
)

const (
	serviceName = "OrderPadStation"
	productName = "Order Pad Station"
	// serviceAccount is made by Windows for this service alone. It has no password
	// and may do next to nothing.
	serviceAccount = `NT SERVICE\` + serviceName
	// stopWithin is a little longer than serve waits for a print.
	stopWithin = 150 * time.Second
	// startWithin includes making a key and upgrading the database.
	startWithin = time.Minute
)

//go:embed station.conf
var newSettings string

// asService runs the station if it was Windows that started this program.
func asService() (handled bool, err error) {
	is, err := svc.IsWindowsService()
	if err != nil || !is {
		return false, err
	}
	return true, svc.Run(serviceName, windowsService{})
}

type windowsService struct{}

// Execute answers Windows while the station runs. A failure ends the service with an
// error, and Windows starts it again.
func (windowsService) Execute(_ []string, requests <-chan svc.ChangeRequest, state chan<- svc.Status) (bool, uint32) {
	state <- svc.Status{State: svc.StartPending}
	stop, cancel := context.WithCancel(context.Background())
	defer cancel()
	ended := make(chan error, 1)
	go func() { ended <- serveInstalled(stop) }()

	// Before the computer shuts down, rather than while: only then is there time for a print.
	running := svc.Status{State: svc.Running, Accepts: svc.AcceptStop | svc.AcceptPreShutdown}
	state <- running
	for {
		select {
		case err := <-ended:
			if err != nil {
				return true, 1
			}
			return false, 0
		case request := <-requests:
			switch request.Cmd {
			case svc.Interrogate:
				state <- running
			case svc.Stop, svc.PreShutdown:
				cancel()
				return finish(ended, state)
			}
		}
	}
}

// finish tells Windows that the station is still stopping until it has.
func finish(ended <-chan error, state chan<- svc.Status) (bool, uint32) {
	pending := svc.Status{State: svc.StopPending, WaitHint: uint32(stopWithin.Milliseconds())}
	state <- pending
	tick := time.NewTicker(2 * time.Second)
	defer tick.Stop()
	for {
		select {
		case <-ended:
			// It was asked to stop, so it isn't to be started again, whatever went wrong.
			return false, 0
		case <-tick.C:
			pending.CheckPoint++
			state <- pending
		}
	}
}

func serveInstalled(stop context.Context) error {
	out, err := openLog(installed.log, filepath.Join(filepath.Dir(installed.log), "station-previous.log"), logLimit)
	if err != nil {
		return err
	}
	defer out.Close()
	logger := slog.New(slog.NewTextHandler(out, nil))
	with, err := serveOptions(nil)
	if err == nil {
		err = serve(stop, with, logger)
	}
	if err != nil {
		logger.Error("the station ended", "error", err)
	}
	return err
}

func manageService(action string, args []string) error {
	if !windows.GetCurrentProcessToken().IsElevated() {
		return explain(windows.ERROR_ACCESS_DENIED)
	}
	switch action {
	case "install":
		given, err := givenSettings("service install", args)
		if err != nil {
			return err
		}
		return installService(given)
	case "stop":
		if len(args) > 0 {
			return errUsage
		}
		err := withService(stopService)
		if errors.Is(err, errNotInstalled) {
			return nil
		}
		return err
	case "remove":
		if len(args) > 1 || len(args) == 1 && args[0] != "-purge" {
			return errUsage
		}
		return removeService(len(args) == 1)
	}
	return errUsage
}

// installService installs the station, or updates one that is. Settings that were
// given replace those kept from before.
func installService(given map[string]string) error {
	root := filepath.Dir(installed.settings)
	if err := trusted(root); err != nil {
		return err
	}
	content, err := os.ReadFile(installed.settings)
	fresh := errors.Is(err, fs.ErrNotExist)
	if fresh {
		content, err = []byte(newSettings), nil
	}
	if err != nil {
		return err
	}
	text := string(content)
	for _, key := range []string{keyPrinter, keyName, keyListen} {
		if value, ok := given[key]; ok {
			text = withSetting(text, key, value)
		}
	}
	settled, err := parseSettings(text)
	if err != nil {
		return fmt.Errorf("%s: %w", installed.settings, err)
	}
	if settled[keyPrinter] == "" {
		return errors.New("name the printer with -printer, or sim to print nothing")
	}

	// Closed to others before anything is written into it.
	if err := secure(root, adminsOnly); err != nil {
		return err
	}
	if fresh {
		err = os.WriteFile(installed.settings, []byte(text), 0o600)
	} else if text != string(content) {
		err = replaceFile(installed.settings, text)
	}
	if err != nil {
		return err
	}

	program, err := os.Executable()
	if err != nil {
		return err
	}
	if err := registerService(program); err != nil {
		return err
	}
	// The account exists only now. It may read its settings, and write its records and log.
	sid, _, _, err := windows.LookupSID("", serviceAccount)
	if err != nil {
		return fmt.Errorf("finding the service's account: %w", err)
	}
	if err := secure(root, adminsOnly+"(A;OICI;FRFX;;;"+sid.String()+")"); err != nil {
		return err
	}
	for _, folder := range []string{installed.data, filepath.Dir(installed.log)} {
		if err := secure(folder, adminsOnly+"(A;OICI;0x1301bf;;;"+sid.String()+")"); err != nil {
			return err
		}
	}
	if err := openFirewall(program); err != nil {
		return err
	}
	if err := restartService(); err != nil {
		return err
	}
	return waitReady(installed.data, startWithin)
}

// adminsOnly gives Windows and administrators full control of a folder, and nobody
// else any, in Windows' notation for permissions. What is inside takes it over.
const adminsOnly = "O:BAD:P(A;OICI;FA;;;SY)(A;OICI;FA;;;BA)"

// secure creates the folder if need be and sets who may use it. The station's key
// is in there, and file modes mean nothing on Windows.
func secure(folder, permissions string) error {
	if err := os.MkdirAll(folder, 0o700); err != nil {
		return err
	}
	wanted, err := windows.SecurityDescriptorFromString(permissions)
	if err != nil {
		return err
	}
	owner, _, err := wanted.Owner()
	if err != nil {
		return err
	}
	list, _, err := wanted.DACL()
	if err != nil {
		return err
	}
	err = windows.SetNamedSecurityInfo(folder, windows.SE_FILE_OBJECT,
		windows.OWNER_SECURITY_INFORMATION|windows.DACL_SECURITY_INFORMATION|windows.PROTECTED_DACL_SECURITY_INFORMATION,
		owner, nil, list, nil)
	if err != nil {
		return fmt.Errorf("securing %s: %w", folder, err)
	}
	return nil
}

// trusted refuses a folder that someone else may have prepared: anyone can create
// one in ProgramData, and its owner could later open it to themself.
func trusted(folder string) error {
	about, err := os.Lstat(folder)
	if errors.Is(err, fs.ErrNotExist) {
		return nil
	}
	if err != nil {
		return err
	}
	refused := fmt.Errorf("%s wasn't made by an administrator: look at what is in it, then rename or delete it", folder)
	if !about.Mode().IsDir() {
		return refused
	}
	found, err := windows.GetNamedSecurityInfo(folder, windows.SE_FILE_OBJECT, windows.OWNER_SECURITY_INFORMATION)
	if err != nil {
		return err
	}
	owner, _, err := found.Owner()
	if err != nil {
		return err
	}
	if !owner.IsWellKnown(windows.WinBuiltinAdministratorsSid) && !owner.IsWellKnown(windows.WinLocalSystemSid) {
		return refused
	}
	return nil
}

// registerService tells Windows to keep program running, without anyone signed in.
func registerService(program string) error {
	manager, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer manager.Disconnect()
	config := mgr.Config{
		ServiceType:    windows.SERVICE_WIN32_OWN_PROCESS,
		StartType:      mgr.StartAutomatic,
		ErrorControl:   mgr.ErrorNormal,
		BinaryPathName: syscall.EscapeArg(program),
		DisplayName:    productName,
		Description:    "Keeps the orders and runs the receipt printer for Madres Order Pad.",
		SidType:        windows.SERVICE_SID_TYPE_UNRESTRICTED,
	}
	service, err := manager.OpenService(serviceName)
	if err == nil {
		err = service.UpdateConfig(config)
	} else if errors.Is(err, windows.ERROR_SERVICE_DOES_NOT_EXIST) {
		config.ServiceStartName = serviceAccount
		service, err = manager.CreateService(serviceName, program, config)
	}
	if err != nil {
		return fmt.Errorf("registering the service: %w", err)
	}
	defer service.Close()
	// The last one is repeated. An hour without trouble starts the count over.
	again := func(after time.Duration) mgr.RecoveryAction {
		return mgr.RecoveryAction{Type: mgr.ServiceRestart, Delay: after}
	}
	if err := service.SetRecoveryActions([]mgr.RecoveryAction{again(5 * time.Second), again(5 * time.Second), again(time.Minute)}, 3600); err != nil {
		return err
	}
	if err := service.SetRecoveryActionsOnNonCrashFailures(true); err != nil {
		return err
	}
	// Otherwise Windows waits only seconds when it shuts down, and could cut off a print.
	patience := uint32(stopWithin.Milliseconds())
	return windows.ChangeServiceConfig2(service.Handle, windows.SERVICE_CONFIG_PRESHUTDOWN_INFO, (*byte)(unsafe.Pointer(&patience)))
}

func withService(work func(*mgr.Service) error) error {
	manager, err := mgr.Connect()
	if err != nil {
		return err
	}
	defer manager.Disconnect()
	service, err := manager.OpenService(serviceName)
	if errors.Is(err, windows.ERROR_SERVICE_DOES_NOT_EXIST) {
		return errNotInstalled
	}
	if err != nil {
		return err
	}
	defer service.Close()
	return work(service)
}

// stopService returns once the program has ended, so that its file can be replaced.
func stopService(service *mgr.Service) error {
	now, err := service.Query()
	if err != nil {
		return err
	}
	if now.State == svc.Stopped {
		return nil
	}
	process, processErr := windows.OpenProcess(windows.SYNCHRONIZE, false, now.ProcessId)
	if processErr == nil {
		defer windows.CloseHandle(process)
	}
	if now.State != svc.StopPending {
		if _, err := service.Control(svc.Stop); err != nil && !errors.Is(err, windows.ERROR_SERVICE_NOT_ACTIVE) {
			return fmt.Errorf("stopping the station: %w", err)
		}
	}
	for deadline := time.Now().Add(stopWithin); ; time.Sleep(200 * time.Millisecond) {
		if now, err = service.Query(); err != nil {
			return err
		}
		if now.State == svc.Stopped {
			break
		}
		if time.Now().After(deadline) {
			return errors.New("the station is still stopping; try again in a few minutes")
		}
	}
	if processErr == nil {
		_, _ = windows.WaitForSingleObject(process, 10_000)
	}
	return nil
}

// restartService makes the installed service read its settings again.
func restartService() error {
	return withService(func(service *mgr.Service) error {
		if err := stopService(service); err != nil {
			return err
		}
		if err := service.Start(); err != nil && !errors.Is(err, windows.ERROR_SERVICE_ALREADY_RUNNING) {
			return fmt.Errorf("starting the station: %w", err)
		}
		return nil
	})
}

// removeService takes the station off this computer. Its records, settings and key
// stay, unless they are to be purged.
func removeService(purge bool) error {
	err := withService(func(service *mgr.Service) error {
		if err := stopService(service); err != nil {
			return err
		}
		return service.Delete()
	})
	if err != nil && !errors.Is(err, errNotInstalled) {
		return err
	}
	closeFirewall()
	if !purge {
		return nil
	}
	root := filepath.Dir(installed.settings)
	if err := trusted(root); err != nil {
		return err
	}
	return os.RemoveAll(root)
}

// openFirewall lets tablets reach the station from this computer's own networks, and
// ask for it by name. Windows often takes a shop's Wi-Fi for a public network, so the
// rule doesn't depend on the kind.
func openFirewall(program string) error {
	closeFirewall()
	for _, rule := range [][]string{{"protocol=TCP"}, {"protocol=UDP", "localport=5353"}} {
		args := append([]string{"advfirewall", "firewall", "add", "rule", "name=" + productName,
			"dir=in", "action=allow", "profile=any", "remoteip=localsubnet", "program=" + program}, rule...)
		if said, err := netsh(args...).CombinedOutput(); err != nil {
			return fmt.Errorf("opening Windows Firewall: %w: %s", err, said)
		}
	}
	return nil
}

// closeFirewall removes the rules. It fails when there are none, which is fine.
func closeFirewall() {
	_ = netsh("advfirewall", "firewall", "delete", "rule", "name="+productName).Run()
}

func netsh(args ...string) *exec.Cmd {
	system, err := windows.GetSystemDirectory()
	if err != nil {
		system = `C:\Windows\System32`
	}
	return exec.Command(filepath.Join(system, "netsh.exe"), args...)
}

// elevateMenu opens the menu again as administrator, as nothing in it works
// without. Windows asks the person first.
func elevateMenu() (handled bool, err error) {
	if windows.GetCurrentProcessToken().IsElevated() || os.Getenv(keyData) != "" {
		return false, nil
	}
	if _, err := os.Stat(filepath.Dir(installed.settings)); err != nil {
		return false, nil // no station is installed
	}
	program, err := os.Executable()
	if err != nil {
		return false, err
	}
	verb, _ := windows.UTF16PtrFromString("runas")
	file, err := windows.UTF16PtrFromString(program)
	if err != nil {
		return false, err
	}
	args, _ := windows.UTF16PtrFromString("menu")
	return true, windows.ShellExecute(0, verb, file, args, nil, windows.SW_SHOWNORMAL)
}
