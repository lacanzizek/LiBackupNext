#!/usr/bin/env python3
"""Local-only FTP/FTPS and restic REST integration test.
Native Go transport: see FTP_TESTING.md; no dlopen or Rust/JNI involved.
Optional C ABI transport: build app/librclone with -buildmode=c-shared,
then pass that .so path as this script's argument.
Requires pyftpdlib, pyOpenSSL and restic. No external services or user credentials.
"""
import base64
import ctypes
import http.client
import json
import multiprocessing
import os
import subprocess
import pathlib
import socket
import sys
import tempfile
import time
from urllib.parse import urlsplit


def ftp_server(root, port, cert, ready, implicit=False):
    from pyftpdlib.authorizers import DummyAuthorizer
    from pyftpdlib.handlers import FTPHandler, TLS_FTPHandler
    from pyftpdlib.servers import FTPServer
    authorizer = DummyAuthorizer()
    authorizer.add_user('fixture', 'fixture-password', root, perm='elradfmwMT')
    authorizer.add_anonymous(root, perm='elradfmwMT')
    class Handler(TLS_FTPHandler if cert else FTPHandler):
        def handle(self):
            if implicit:
                self.secure_connection(self.ssl_context)
            else:
                super().handle()

        def handle_ssl_established(self):
            if implicit:
                FTPHandler.handle(self)
            else:
                super().handle_ssl_established()
    Handler.authorizer = authorizer
    Handler.auth_failed_timeout = 0
    if cert:
        Handler.certfile = cert
        Handler.tls_control_required = True
        Handler.tls_data_required = True
    server = FTPServer(('127.0.0.1', port), Handler)
    pathlib.Path(ready).touch()
    server.serve_forever(timeout=0.1)


def main(library):
    class Result(ctypes.Structure):
        _fields_ = [('Output', ctypes.c_void_p), ('Status', ctypes.c_int)]
    lib = None
    bridge = None
    if library == '--rpc-executable':
        bridge = subprocess.Popen([sys.argv[2], '-test.run=^TestFTPRPCBridge$'],
            env=dict(os.environ, LIBACKUP_FTP_RPC='1'), stdin=subprocess.PIPE,
            stdout=subprocess.PIPE, text=True, bufsize=1)
    else:
        lib = ctypes.CDLL(str(pathlib.Path(library).resolve()))
        lib.RcloneRPC.argtypes = [ctypes.c_char_p, ctypes.c_char_p]
        lib.RcloneRPC.restype = Result
        lib.RcloneObscure.argtypes = [ctypes.c_char_p]
        lib.RcloneObscure.restype = ctypes.c_void_p
        lib.RcloneFreeString.argtypes = [ctypes.c_void_p]
        lib.RcloneInitialize()

    def exchange(data):
        bridge.stdin.write(json.dumps(data) + '\n')
        bridge.stdin.flush()
        line = bridge.stdout.readline()
        assert line, 'Go RPC test process terminated unexpectedly'
        return json.loads(line)

    def rpc(method, args, success=True):
        if bridge:
            reply = exchange({'method':method, 'args':args})
            status, body = reply['status'], reply['body']
        else:
            result = lib.RcloneRPC(method.encode(), json.dumps(args).encode())
            try:
                status, body = result.Status, json.loads(ctypes.string_at(result.Output))
            finally:
                lib.RcloneFreeString(result.Output)
        if success:
            assert status == 200, (method, status, body)
        else:
            assert status != 200, (method, 'unexpected success')
        return body

    def obscure(password):
        if bridge:
            return exchange({'method':'test/obscure', 'password':password})['body']
        ptr = lib.RcloneObscure(password.encode())
        try:
            return ctypes.string_at(ptr).decode()
        finally:
            lib.RcloneFreeString(ptr)

    def request(addr, method, path, body=None, headers=None, auth=True):
        parsed = urlsplit('http://' + addr)
        conn = http.client.HTTPConnection(parsed.hostname, parsed.port, timeout=15)
        h = dict(headers or {})
        if auth:
            h['Authorization'] = 'Basic ' + base64.b64encode(b'local:fixture-token').decode()
        conn.request(method, path, body=body, headers=h)
        response = conn.getresponse()
        result = response.status, response.read()
        conn.close()
        return result

    processes = []
    try:
        with tempfile.TemporaryDirectory(prefix='libackup-ftp-') as tmp:
            root = pathlib.Path(tmp)
            from OpenSSL import crypto
            key = crypto.PKey(); key.generate_key(crypto.TYPE_RSA, 2048)
            certificate = crypto.X509()
            certificate.get_subject().CN = 'localhost'
            certificate.set_serial_number(1)
            certificate.gmtime_adj_notBefore(0); certificate.gmtime_adj_notAfter(3600)
            certificate.set_issuer(certificate.get_subject()); certificate.set_pubkey(key)
            certificate.sign(key, 'sha256')
            cert = root/'server.pem'
            cert.write_bytes(crypto.dump_privatekey(crypto.FILETYPE_PEM, key) + crypto.dump_certificate(crypto.FILETYPE_PEM, certificate))
            for mode in ('ftp', 'explicit', 'implicit'):
                tls = mode != 'ftp'
                data = root/mode; data.mkdir()
                with socket.socket() as sock:
                    sock.bind(('127.0.0.1', 0)); port = sock.getsockname()[1]
                ready = data / '.ready'
                proc = multiprocessing.Process(target=ftp_server, args=(str(data), port, str(cert) if tls else None, str(ready), mode == 'implicit'))
                proc.start(); processes.append(proc)
                deadline = time.monotonic() + 10
                while not ready.exists() and proc.is_alive() and time.monotonic() < deadline:
                    time.sleep(0.05)
                assert ready.exists(), 'FTP fixture failed to start'
                ready.unlink()
                fs = {'type':'ftp', '_root':'/', 'host':'127.0.0.1', 'port':str(port),
                      'user':'fixture', 'pass':obscure('fixture-password'),
                      'tls':str(mode == 'implicit').lower(), 'explicit_tls':str(mode == 'explicit').lower(), 'no_check_certificate':'false'}
                if tls:
                    rpc('operations/list', {'fs':fs, 'remote':''}, success=False)
                    print('PASS: FTPS rejects untrusted certificate', flush=True)
                    fs['no_check_certificate'] = 'true'
                rpc('operations/list', {'fs':dict(fs, **{'pass':obscure('wrong-password')}), 'remote':''}, success=False)
                print('PASS: wrong FTP credentials rejected', flush=True)
                rpc('operations/mkdir', {'fs':fs, 'remote':'仓库'})
                listed = rpc('operations/list', {'fs':fs, 'remote':''})
                assert any(item['Name'] == '仓库' for item in listed['list']), listed
                anon = dict(fs, user='anonymous', **{'pass':obscure('anonymous@')})
                rpc('operations/list', {'fs':anon, 'remote':''})
                print('PASS: authenticated and anonymous directory browsing, UTF-8 mkdir', flush=True)
                served = rpc('serve/start', {'type':'restic', 'fs':dict(fs, _root='/仓库'),
                    'addr':['127.0.0.1:0'], 'user':'local', 'pass':'fixture-token'})
                try:
                    addr = served['addr']
                    env = dict(os.environ, RESTIC_REPOSITORY='rest:http://local:fixture-token@' + addr + '/', RESTIC_PASSWORD='integration-test-only')
                    sample = root / 'restore-verification.txt'
                    sample.write_text('FTP repository round-trip verification\n' * 128)
                    try:
                        subprocess.run(['restic', 'init'], env=env, check=True,
                            stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, timeout=40)
                    except subprocess.CalledProcessError as exc:
                        raise AssertionError('restic init failed: ' + exc.stdout) from exc
                    subprocess.run(['restic', 'backup', str(sample)], env=env, check=True,
                        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=40)
                    restored = root / 'restored'
                    subprocess.run(['restic', 'restore', 'latest', '--target', str(restored)], env=env, check=True,
                        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=40)
                    assert (restored / str(sample).lstrip('/')).read_text() == sample.read_text()
                    subprocess.run(['restic', 'check'], env=env, check=True,
                        stdout=subprocess.PIPE, stderr=subprocess.STDOUT, timeout=40)
                    print('PASS: real restic init, backup, restore and check over ' + mode, flush=True)
                    status, _ = request(addr, 'GET', '/config', auth=False)
                    assert status == 401, status
                    status, _ = request(addr, 'POST', '/?create=true', b'')
                    assert status == 200, status
                    payload = b'backup-content-0123456789'
                    status, _ = request(addr, 'POST', '/config', payload)
                    assert status == 200, status
                    assert request(addr, 'GET', '/config') == (200, payload)
                    assert request(addr, 'GET', '/config', headers={'Range':'bytes=7-13'}) == (206, payload[7:14])
                    status, _ = request(addr, 'POST', '/snapshots/01234567', payload)
                    assert status == 200, status
                    status, body = request(addr, 'GET', '/snapshots/', headers={'Accept':'application/vnd.x.restic.rest.v2'})
                    assert status == 200 and b'01234567' in body, (status, body)
                    status, _ = request(addr, 'DELETE', '/snapshots/01234567')
                    assert status == 200, status
                    assert request(addr, 'GET', '/snapshots/01234567')[0] == 404
                    print('PASS: restic HTTP auth, create, write, read, range, list, delete over ' + mode, flush=True)
                finally:
                    rpc('serve/stop', {'id':served['id']})
                proc.terminate(); proc.join(5)
            print('ALL FTP / EXPLICIT FTPS / IMPLICIT FTPS INTEGRATION TESTS PASSED', flush=True)
    finally:
        for proc in processes:
            if proc.is_alive(): proc.terminate()
            proc.join(5)
        if bridge:
            bridge.stdin.close()
            try:
                bridge.wait(timeout=10)
            except subprocess.TimeoutExpired:
                bridge.kill()
                bridge.wait()
        if lib:
            lib.RcloneFinalize()


if __name__ == '__main__':
    main(sys.argv[1])
