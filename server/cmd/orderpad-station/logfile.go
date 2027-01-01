package main

import (
	"os"
	"sync"
)

// logLimit is how large the log may grow. One older file is kept beside it.
const logLimit = 5 << 20

// logFile is a log for a service that has no one reading what it prints.
type logFile struct {
	path, previous string
	limit          int64

	mu   sync.Mutex
	file *os.File
	size int64
}

func openLog(path, previous string, limit int64) (*logFile, error) {
	l := &logFile{path: path, previous: previous, limit: limit}
	return l, l.open()
}

func (l *logFile) open() error {
	file, err := os.OpenFile(l.path, os.O_WRONLY|os.O_CREATE|os.O_APPEND, 0o600)
	if err != nil {
		return err
	}
	about, err := file.Stat()
	if err != nil {
		file.Close()
		return err
	}
	l.file, l.size = file, about.Size()
	return nil
}

func (l *logFile) Write(line []byte) (int, error) {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.file == nil || l.size > 0 && l.size+int64(len(line)) > l.limit {
		if l.file != nil {
			l.file.Close()
			l.file = nil
			// If it can't be moved, the log goes on in the same file.
			_ = os.Rename(l.path, l.previous)
		}
		if err := l.open(); err != nil {
			return 0, err
		}
	}
	n, err := l.file.Write(line)
	l.size += int64(n)
	return n, err
}

func (l *logFile) Close() error {
	l.mu.Lock()
	defer l.mu.Unlock()
	if l.file == nil {
		return nil
	}
	err := l.file.Close()
	l.file = nil
	return err
}
