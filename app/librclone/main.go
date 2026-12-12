// 精简版 librclone：把 rclone 编成进程内调用的 C 共享库。
//
// 只注册 local / WebDAV / FTP（含 FTPS）/ SFTP / SMB 后端，以及本项目需要的 RC 端点：
//   - cmd/serve + cmd/serve/restic → serve/start type=restic、serve/stop、serve/list
//   - fs/operations                 → operations/list、operations/mkdir
//
// 官方 librclone/librclone.go 默认 import backend/all + mount/cmount + sync，
// 这里全部裁掉，产物从 29MB 降到约 19MB。新增后端 / RC 端点时改这里的 import。
package main

/*
#include <stdlib.h>

struct RcloneRPCResult {
	char*	Output;
	int	Status;
};
*/
import "C"

import (
	"os"
	"unsafe"

	"github.com/rclone/rclone/fs"
	"github.com/rclone/rclone/fs/config/obscure"
	rclonelog "github.com/rclone/rclone/fs/log"
	"github.com/rclone/rclone/librclone/librclone"

	_ "github.com/rclone/rclone/backend/ftp"
	_ "github.com/rclone/rclone/backend/local"
	_ "github.com/rclone/rclone/backend/sftp"
	_ "github.com/rclone/rclone/backend/smb"
	_ "github.com/rclone/rclone/backend/webdav"
	_ "github.com/rclone/rclone/cmd/serve"
	_ "github.com/rclone/rclone/cmd/serve/restic"
	_ "github.com/rclone/rclone/fs/operations"
)

//export RcloneInitialize
func RcloneInitialize() {
	librclone.Initialize()
}

//export RcloneFinalize
func RcloneFinalize() {
	librclone.Finalize()
}

// RcloneSetLogFile 把 rclone 的日志写进指定文件。
//
// :root 的 stdout / stderr 都是 /dev/null，rclone 说明「远端为什么失败」的那行
// `list failed: %#v %T`（ERROR 级）会被丢掉。级别不动（NOTICE）：ERROR 照样记，
// DEBUG 会在整批备份里写进几万个对象级条目。
//
//export RcloneSetLogFile
func RcloneSetLogFile(path *C.char) {
	file := C.GoString(path)

	// lumberjack 首次写入才建文件，且是 0600 root:root —— 主进程既读不了也截断不了。
	// 先自己建好并 chmod 0666（umask 022 会把 0666 削成 0644，必须显式做）。
	if f, err := os.OpenFile(file, os.O_WRONLY|os.O_CREATE|os.O_APPEND, 0o666); err == nil {
		_ = f.Close()
		_ = os.Chmod(file, 0o666)
	}

	rclonelog.Opt.File = file
	// 有上限才走 lumberjack 轮转，否则无界 append
	rclonelog.Opt.MaxSize = 8 * fs.Mebi
	rclonelog.Opt.MaxBackups = 1
	rclonelog.InitLogging()
}

//export RcloneRPC
func RcloneRPC(method *C.char, input *C.char) (result C.struct_RcloneRPCResult) {
	output, status := librclone.RPC(C.GoString(method), C.GoString(input))
	result.Output = C.CString(output)
	result.Status = C.int(status)
	return result
}

//export RcloneFreeString
func RcloneFreeString(str *C.char) {
	C.free(unsafe.Pointer(str))
}

// RcloneObscure 把明文服务密码转成 rclone 配置里要求的混淆形式。
//
// inline fs 配置（以及 connection string）都会对 pass 做 Reveal，
// 直接写明分会报 "couldn't decrypt password"。服务端 HTTP basic auth
// 的 user/pass 不走 Reveal，不需要这个转换。
//
//export RcloneObscure
func RcloneObscure(plain *C.char) *C.char {
	return C.CString(obscure.MustObscure(C.GoString(plain)))
}

func main() {}
