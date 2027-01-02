// Package kitecore host side note: singbox_import.go pins the sing-box
// dependency into the module so a single `gomobile bind` can produce ONE
// native library containing both the mihomo core (kitecore) and the
// sing-box core (libbox). Two separate gomobile AARs cannot coexist in one
// process: both ship a go.Seq class and each .so requires its own
// Java_go_Seq_init JNI glue initialization, which Java can only bind once.
package kitecore

import (
	_ "github.com/sagernet/sing-box/experimental/libbox"
)
