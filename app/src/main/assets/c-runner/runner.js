const notify = (value) => globalThis.kosenC.postMessage(JSON.stringify(value));
let worker;
let active;
let timer;

function finish(value, resetWorker = false) {
    if (!active) return;
    clearTimeout(timer);
    const { id } = active;
    active = undefined;
    if (resetWorker) {
        worker?.terminate();
        worker = undefined;
    }
    notify({ ...value, id });
}

globalThis.startC = (request) => {
    if (active) return;
    active = request;
    try {
        if (!worker) {
            worker = new Worker(new URL('./worker.js', import.meta.url), { type: 'module' });
            worker.onmessage = ({ data }) => {
                if (!active || data.id !== active.id) return;
                if (data.type === 'finished') {
                    finish(data);
                } else {
                    if (data.type === 'running') {
                        clearTimeout(timer);
                        timer = setTimeout(() => finish({ type: 'timeout' }, true), 5000);
                    } else if (data.type === 'waitingForInput') {
                        clearTimeout(timer);
                    }
                    notify(data);
                }
            };
            worker.onerror = ({ message }) => finish({ type: 'error', text: message }, true);
            worker.onmessageerror = () => finish({ type: 'error' }, true);
        }
        timer = setTimeout(() => finish({ type: 'timeout' }, true), 45000);
        worker.postMessage(request);
    } catch (error) {
        finish({ type: 'error', text: String(error) }, true);
    }
};

globalThis.stopC = () => finish({ type: 'stopped' }, true);
notify({ type: 'ready' });
