package auth

import (
	"crypto/ecdsa"
	"crypto/elliptic"
	"crypto/pbkdf2"
	"crypto/rand"
	"crypto/sha256"
	"crypto/tls"
	"crypto/x509"
	"crypto/x509/pkix"
	"encoding/base64"
	"encoding/binary"
	"encoding/pem"
	"errors"
	"io/fs"
	"math/big"
	"os"
	"path/filepath"
	"time"
)

// The station check is deliberately slow to compute, so nobody can grind out a
// second key whose check matches. The app uses the same numbers.
const (
	checkSalt       = "orderpad station check v1"
	checkIterations = 600_000
	checkLength     = 8
)

// Identity is the station's key and certificate.
type Identity struct {
	Certificate tls.Certificate
	// Check is the short code, printed on each sign-in slip, that a tablet
	// compares with the certificate it is shown.
	Check string
	// ID is what a tablet that joined looks for on the network, taken from the key
	// that it remembers. It proves nothing by itself.
	ID string
}

// idLength must match stationId in the app's Nearby.kt.
const idLength = 16

func stationID(publicKeyInfo []byte) string {
	pin := sha256.Sum256(publicKeyInfo)
	return base64.StdEncoding.EncodeToString(pin[:])[:idLength]
}

// StationCheck derives the check from a certificate's public key.
func StationCheck(publicKeyInfo []byte) (string, error) {
	password := base64.StdEncoding.EncodeToString(publicKeyInfo)
	key, err := pbkdf2.Key(sha256.New, password, []byte(checkSalt), checkIterations, 8)
	if err != nil {
		return "", err
	}
	value := binary.BigEndian.Uint64(key)
	out := make([]byte, checkLength)
	for i := range out {
		out[i] = Alphabet[value%uint64(len(Alphabet))]
		value /= uint64(len(Alphabet))
	}
	return string(out), nil
}

// LoadIdentity reads the station's key from dir, creating it the first time.
// Nobody ever handles these files: the app pins the public key, not a
// certificate authority, so there is nothing to renew.
func LoadIdentity(dir string) (Identity, error) {
	certPath, keyPath := filepath.Join(dir, "cert.pem"), filepath.Join(dir, "key.pem")
	_, certErr := os.Stat(certPath)
	_, keyErr := os.Stat(keyPath)
	switch {
	case errors.Is(certErr, fs.ErrNotExist) && errors.Is(keyErr, fs.ErrNotExist):
		if err := generate(certPath, keyPath); err != nil {
			return Identity{}, err
		}
	case certErr != nil || keyErr != nil:
		// Replacing one would silently orphan every paired tablet.
		return Identity{}, errors.New("cert.pem and key.pem must both be present (restore them from a backup)")
	}
	certificate, err := tls.LoadX509KeyPair(certPath, keyPath)
	if err != nil {
		return Identity{}, err
	}
	leaf, err := x509.ParseCertificate(certificate.Certificate[0])
	if err != nil {
		return Identity{}, err
	}
	check, err := StationCheck(leaf.RawSubjectPublicKeyInfo)
	if err != nil {
		return Identity{}, err
	}
	return Identity{Certificate: certificate, Check: check, ID: stationID(leaf.RawSubjectPublicKeyInfo)}, nil
}

func generate(certPath, keyPath string) error {
	key, err := ecdsa.GenerateKey(elliptic.P256(), rand.Reader)
	if err != nil {
		return err
	}
	serial, err := rand.Int(rand.Reader, new(big.Int).Lsh(big.NewInt(1), 127))
	if err != nil {
		return err
	}
	// Fixed, very wide dates: the station may have no reliable clock.
	template := &x509.Certificate{
		SerialNumber:          serial,
		Subject:               pkix.Name{CommonName: "orderpad station"},
		NotBefore:             time.Date(2000, 1, 1, 0, 0, 0, 0, time.UTC),
		NotAfter:              time.Date(2099, 12, 31, 0, 0, 0, 0, time.UTC),
		KeyUsage:              x509.KeyUsageDigitalSignature,
		ExtKeyUsage:           []x509.ExtKeyUsage{x509.ExtKeyUsageServerAuth},
		BasicConstraintsValid: true,
		DNSNames:              []string{"orderpad"},
	}
	der, err := x509.CreateCertificate(rand.Reader, template, template, &key.PublicKey, key)
	if err != nil {
		return err
	}
	keyDER, err := x509.MarshalPKCS8PrivateKey(key)
	if err != nil {
		return err
	}
	if err := os.WriteFile(keyPath, pem.EncodeToMemory(&pem.Block{Type: "PRIVATE KEY", Bytes: keyDER}), 0o600); err != nil {
		return err
	}
	return os.WriteFile(certPath, pem.EncodeToMemory(&pem.Block{Type: "CERTIFICATE", Bytes: der}), 0o644)
}
