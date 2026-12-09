//go:build !android

package main

import "context"

// platformContext: off Android, sing-box needs no platform interface.
func platformContext(ctx context.Context) context.Context { return ctx }

// fillStdio: only Android's engines free fd 0 (see platform_android.go).
func fillStdio() {}
