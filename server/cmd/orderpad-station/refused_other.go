//go:build !windows

package main

import "syscall"

const syscallRefused = syscall.EACCES
