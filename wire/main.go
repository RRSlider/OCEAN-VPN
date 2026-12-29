// Android passes the TUN descriptor over an app-private Unix socket.
// No keys, profile data or diagnostics are exposed on the command line.
package main

import (
	"encoding/binary"
	"golang.org/x/sys/unix"
	"golang.zx2c4.com/wireguard/conn"
	"golang.zx2c4.com/wireguard/device"
	"golang.zx2c4.com/wireguard/tun"
	"io"
	"net"
	"os"
	"strconv"
	"strings"
	"time"
)

func check(ok bool) {
	if !ok {
		os.Exit(1)
	}
}

type protected struct {
	conn.Bind
	socket *net.UnixConn
}

func (b *protected) Open(port uint16) ([]conn.ReceiveFunc, uint16, error) {
	f, p, e := b.Bind.Open(port)
	if e != nil {
		return nil, 0, e
	}
	s := b.Bind.(*conn.StdNetBind)
	a, e := s.PeekLookAtSocketFd4()
	check(e == nil)
	z, e := s.PeekLookAtSocketFd6()
	check(e == nil)
	_, _, e = b.socket.WriteMsgUnix([]byte{'P'}, unix.UnixRights(a, z), nil)
	check(e == nil)
	var ack [1]byte
	_, e = io.ReadFull(b.socket, ack[:])
	check(e == nil && ack[0] == 'Y')
	return f, p, nil
}
func main() {
	c, e := net.DialUnix("unix", nil, &net.UnixAddr{Name: os.Args[1], Net: "unix"})
	check(e == nil)
	data, e := io.ReadAll(io.LimitReader(os.Stdin, 8192))
	check(e == nil && len(data) < 8192)
	oob := make([]byte, unix.CmsgSpace(4))
	_, n, _, _, e := c.ReadMsgUnix(make([]byte, 1), oob)
	check(e == nil)
	m, e := unix.ParseSocketControlMessage(oob[:n])
	check(e == nil && len(m) == 1)
	fd, e := unix.ParseUnixRights(&m[0])
	check(e == nil && len(fd) == 1)
	t, _, e := tun.CreateUnmonitoredTUNFromFD(fd[0])
	check(e == nil)
	d := device.NewDevice(t, &protected{conn.NewStdNetBind(), c}, device.NewLogger(device.LogLevelSilent, ""))
	check(d.IpcSet(string(data)) == nil && d.Up() == nil)
	_, e = c.Write([]byte{'R'})
	check(e == nil)
	for range time.Tick(time.Second) {
		stats, e := d.IpcGet()
		check(e == nil)
		var packet [17]byte
		packet[0] = 'S'
		for _, line := range strings.Split(stats, "\n") {
			k, v, _ := strings.Cut(line, "=")
			if k == "rx_bytes" || k == "tx_bytes" {
				x, e := strconv.ParseUint(v, 10, 64)
				check(e == nil)
				i := 1
				if k == "tx_bytes" {
					i = 9
				}
				binary.BigEndian.PutUint64(packet[i:], x)
			}
		}
		_, e = c.Write(packet[:])
		check(e == nil)
	}
}
