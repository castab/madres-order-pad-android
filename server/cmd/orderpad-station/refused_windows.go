package main

import "syscall"

// syscallRefused is how Windows refuses a connection to a socket (WSAEACCES).
const syscallRefused = syscall.Errno(10013)
