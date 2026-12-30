import { commands } from './clang/bundle.js';
import { WASI, ConsoleStdout, Fd, OpenFile, PreopenDirectory, wasi as definitions } from './wasi/index.js';

const outputLimit = 64 * 1024;
const fileLimit = 4 * 1024 * 1024;
const noSpace = 51;

class ConsoleInput extends Fd {
    constructor(initial, readLine) {
        super();
        this.pending = new TextEncoder().encode(initial);
        this.readLine = readLine;
        this.ended = false;
    }

    fd_fdstat_get() {
        const fdstat = new definitions.Fdstat(definitions.FILETYPE_CHARACTER_DEVICE, 0);
        fdstat.fs_rights_base = BigInt(definitions.RIGHTS_FD_READ);
        return { ret: 0, fdstat };
    }

    fd_read(size) {
        if (size > 0 && this.pending.length === 0 && !this.ended) {
            this.pending = this.readLine();
            this.ended = this.pending.length === 0;
        }
        const data = this.pending.subarray(0, size);
        this.pending = this.pending.subarray(data.length);
        return { ret: 0, data };
    }
}

function capture(send) {
    let length = 0;
    let pending = '';
    let flushAt = 0;
    let limited = false;

    function flush() {
        if (pending) {
            send(pending);
            pending = '';
        }
        flushAt = performance.now() + 80;
    }
    function channel() {
        const decoder = new TextDecoder();
        return (bytes) => {
            if (length >= outputLimit) {
                if (!limited) {
                    limited = true;
                    pending += '\n[… 出力の上限に達しました …]\n';
                    flush();
                }
                return;
            }
            const chunk = bytes?.subarray(0, outputLimit - length);
            length += chunk?.length ?? 0;
            pending += bytes == null ? decoder.decode() : decoder.decode(chunk, { stream: true });
            if (pending.length >= 2048 || performance.now() >= flushAt) flush();
        };
    }
    return { channel, flush };
}

function addFileLimits(wasi) {
    const imports = wasi.wasiImport;
    let allocated = 0;
    function reserve(size) {
        if (size < 0 || size > fileLimit - allocated) return false;
        allocated += size;
        return true;
    }
    for (const name of ['fd_write', 'fd_pwrite']) {
        const original = imports[name];
        imports[name] = (fd, iovs, count, ...rest) => {
            if (fd >= 3) {
                const view = new DataView(wasi.inst.exports.memory.buffer);
                if (count > 1024 || iovs + count * 8 > view.byteLength) return noSpace;
                let length = 0;
                for (let index = 0; index < count; index++) {
                    length += view.getUint32(iovs + index * 8 + 4, true);
                }
                const offset = name === 'fd_pwrite' ? Number(rest[0]) : 0;
                if (offset < 0 || length + offset > fileLimit || !reserve(length)) return noSpace;
            }
            return original(fd, iovs, count, ...rest);
        };
    }
    const sizeFile = imports.fd_filestat_set_size;
    const allocateFile = imports.fd_allocate;
    const seekFile = imports.fd_seek;
    imports.fd_filestat_set_size = (fd, size) => reserve(Number(size)) ? sizeFile(fd, size) : noSpace;
    imports.fd_allocate = (fd, offset, size) =>
        offset >= 0n && reserve(Number(offset + size)) ? allocateFile(fd, offset, size) : noSpace;
    imports.fd_seek = (fd, offset, ...rest) => {
        // Limit sparse files as well as the number of bytes written.
        const file = wasi.fds[fd];
        if (fd >= 3 && file instanceof OpenFile) {
            const position = offset + (rest[0] === 1 ? file.file_pos : rest[0] === 2 ? file.file.size : 0n);
            if (position < 0n || position > BigInt(fileLimit)) return noSpace;
        }
        return seekFile(fd, offset, ...rest);
    };
}

export async function execute(request, notify) {
    const send = (data) => notify({ id: request.id, ...data });
    const captureOutput = capture((text) => send({ type: 'output', text }));
    const out = captureOutput.channel();
    const err = captureOutput.channel();
    try {
        const sources = { 'main.c': request.source };
        const sourceNames = ['main.c'];
        if (request.run) {
            sources['console.c'] = `
                #include <stdio.h>
                static void __attribute__((constructor)) setup_stdout(void) {
                    setvbuf(stdout, NULL, _IONBF, 0);
                }
            `;
            sourceNames.push('console.c');
        }
        const files = await commands.clang([
            '--target=wasm32-wasip1', '-std=c17', '-Wall', '-Wextra',
            '-Wl,--max-memory=67108864', ...sourceNames, '-lm', '-o', 'main.wasm',
        ], sources, { stdout: out, stderr: err });
        captureOutput.flush();
        if (!(files?.['main.wasm'] instanceof Uint8Array)) throw new Error('No executable was generated.');
        if (!request.run) {
            send({ type: 'finished', stage: 'compile', code: 0 });
            return;
        }
        const input = new ConsoleInput(request.stdin, () => {
            // Only the worker blocks. The local Android request is released by a line, EOF, or stop.
            captureOutput.flush();
            send({ type: 'waitingForInput' });
            const response = new XMLHttpRequest();
            response.open('GET', new URL('./stdin/' + request.id, import.meta.url), false);
            response.responseType = 'arraybuffer';
            response.send();
            if (response.status !== 200) throw new Error('Could not read console input.');
            send({ type: 'running' });
            return new Uint8Array(response.response);
        });
        const wasi = new WASI(['main'], [], [
            input,
            new ConsoleStdout(out),
            new ConsoleStdout(err),
            new PreopenDirectory('.', new Map()),
        ]);
        addFileLimits(wasi);
        const { instance } = await WebAssembly.instantiate(files['main.wasm'], {
            wasi_snapshot_preview1: wasi.wasiImport,
        });
        send({ type: 'running' });
        let code;
        try {
            code = wasi.start(instance);
        } catch (error) {
            send({ type: 'error', text: String(error) });
            return;
        } finally {
            out(null);
            err(null);
            captureOutput.flush();
        }
        send({ type: 'finished', stage: 'run', code });
    } catch (error) {
        captureOutput.flush();
        if (Number.isInteger(error?.code)) {
            send({ type: 'finished', stage: 'compile', code: error.code });
        } else {
            send({ type: 'error', text: String(error) });
        }
    }
}

globalThis.onmessage = ({ data }) => execute(data, (message) => globalThis.postMessage(message));
