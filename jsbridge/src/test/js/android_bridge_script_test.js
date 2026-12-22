const test = require('node:test');
const assert = require('node:assert/strict');
const fs = require('node:fs');
const path = require('node:path');
const vm = require('node:vm');

const script = fs.readFileSync(
    path.resolve(__dirname, '../../main/assets/android_bridge_script.js'),
    'utf8'
);

function createHarness(options = {}) {
    const sent = [];
    const responses = [];
    const events = [];
    const timers = new Map();
    const errors = [];
    let timerId = 0;
    const window = {WVJBCallbacks: options.hasOwnProperty('jobs') ? options.jobs : []};
    if (options.existingBridge) {
        window.WebViewJavascriptBridge = options.existingBridge;
    }
    const document = {
        createEvent() {
            return {initEvent(name) { this.type = name; }};
        },
        dispatchEvent(event) {
            events.push(event.type);
        }
    };
    const AndroidBridge = {
        callFromWeb(...args) {
            assert.equal(args.length, 1);
            sent.push({
                message: JSON.parse(args[0])
            });
        },
        onResponseFromWeb(...args) {
            assert.equal(args.length, 1);
            responses.push({
                message: JSON.parse(args[0])
            });
        },
        isDebug() {
            return 'false';
        }
    };
    window.AndroidBridge = AndroidBridge;
    const context = {
        window,
        document,
        AndroidBridge,
        console: {
            log() {},
            error(...args) {
                errors.push(args);
            }
        },
        setTimeout(callback, delay) {
            if (!delay) {
                callback();
                return 0;
            }
            const id = ++timerId;
            timers.set(id, callback);
            return id;
        },
        clearTimeout(id) {
            timers.delete(id);
        }
    };
    const result = vm.runInNewContext(script, context);
    return {
        result,
        window,
        sent,
        responses,
        events,
        timers,
        errors,
        reinject() {
            return vm.runInNewContext(script, context);
        }
    };
}

test('send reaches the default JavaScript handler', () => {
    const harness = createHarness();
    let received;
    harness.window.WebViewJavascriptBridge.init(data => {
        received = data;
    });

    harness.window.WebViewJavascriptBridge._dispatchMessage(JSON.stringify({data: 'hello'}));

    assert.equal(received, 'hello');
});

test('reinjection preserves registered handlers and pending callbacks', () => {
    const harness = createHarness();
    let received;
    let response;
    harness.window.WebViewJavascriptBridge.registerHandler('work', data => {
        received = data;
    });
    harness.window.WebViewJavascriptBridge.callHandler('pending', null, data => {
        response = data;
    });

    harness.reinject();
    harness.window.WebViewJavascriptBridge._dispatchMessage(JSON.stringify({handlerName: 'work', data: 'ok'}));
    harness.window.WebViewJavascriptBridge._dispatchMessage(JSON.stringify({
        responseId: harness.sent[0].message.callbackId,
        responseData: 'done'
    }));

    assert.equal(received, 'ok');
    assert.equal(response, 'done');
});

test('an initialized legacy bridge is preserved during injection', () => {
    const legacyBridge = {
        inited: true,
        registerHandler() {},
        callHandler() {},
        _dispatchMessage() {}
    };
    const harness = createHarness({existingBridge: legacyBridge});

    assert.equal(harness.window.WebViewJavascriptBridge, legacyBridge);
    assert.deepEqual(harness.events, []);
});

test('callHandler supports data omission with a callback', () => {
    const harness = createHarness();

    harness.window.WebViewJavascriptBridge.callHandler('work', () => {});

    assert.ok(harness.sent[0].message.callbackId);
    assert.equal('data' in harness.sent[0].message, false);
});

test('callHandler preserves explicit null data', () => {
    const harness = createHarness();

    harness.window.WebViewJavascriptBridge.callHandler('work', null, () => {});

    assert.equal('data' in harness.sent[0].message, true);
    assert.equal(harness.sent[0].message.data, null);
});

test('missing named handler falls back to the default JavaScript handler', () => {
    const harness = createHarness();
    harness.window.WebViewJavascriptBridge.init((data, respond) => {
        respond('default:' + data);
    });

    harness.window.WebViewJavascriptBridge._dispatchMessage(JSON.stringify({
        handlerName: 'missingMethod',
        callbackId: 'JAVA_1',
        data: 'payload'
    }));

    assert.equal(harness.responses[0].message.responseData, 'default:payload');
    assert.equal(harness.responses[0].message.responseId, 'JAVA_1');
});

test('throwing handler returns an error containing its method name', () => {
    const harness = createHarness();
    harness.window.WebViewJavascriptBridge.registerHandler('brokenMethod', () => {
        throw new Error('boom');
    });

    harness.window.WebViewJavascriptBridge._dispatchMessage(JSON.stringify({
        handlerName: 'brokenMethod',
        callbackId: 'JAVA_2'
    }));

    assert.equal(harness.responses[0].message.error.code, 'HANDLER_EXCEPTION');
    assert.equal(harness.responses[0].message.error.handlerName, 'brokenMethod');
    assert.ok(harness.errors.some(args => String(args[0]).includes('handlerName=brokenMethod')));
});

test('throwing response callback is removed before invocation', () => {
    const harness = createHarness();
    let calls = 0;
    harness.window.WebViewJavascriptBridge.callHandler('work', null, () => {
        calls++;
        throw new Error('boom');
    });
    const message = JSON.stringify({
        responseId: harness.sent[0].message.callbackId,
        responseData: 'ok'
    });

    harness.window.WebViewJavascriptBridge._dispatchMessage(message);
    harness.window.WebViewJavascriptBridge._dispatchMessage(message);

    assert.equal(calls, 1);
});

test('removeHandler unregisters the JavaScript handler', () => {
    const harness = createHarness();
    let called = false;
    harness.window.WebViewJavascriptBridge.registerHandler('work', () => {
        called = true;
    });

    harness.window.WebViewJavascriptBridge.removeHandler('work');
    harness.window.WebViewJavascriptBridge._dispatchMessage(JSON.stringify({handlerName: 'work'}));

    assert.equal(called, false);
});

test('init without a default handler is idempotent', () => {
    const harness = createHarness();

    harness.window.WebViewJavascriptBridge.init();

    assert.equal(harness.window.WebViewJavascriptBridge.init(), false);
});

test('ready jobs are isolated and the ready event always fires', () => {
    let secondCalled = false;
    const harness = createHarness({
        jobs: [
            () => { throw new Error('boom'); },
            () => { secondCalled = true; }
        ]
    });

    assert.equal(secondCalled, true);
    assert.deepEqual(harness.events, ['WebViewJavascriptBridgeReady']);
});

test('non-array WVJBCallbacks does not break bridge initialization', () => {
    const harness = createHarness({jobs: 'not-an-array'});

    assert.equal(harness.result, true);
    assert.deepEqual(harness.events, ['WebViewJavascriptBridgeReady']);
});

test('late Native response is delivered after the previous timeout duration', () => {
    const harness = createHarness();
    let calls = 0;
    let response;
    let error;
    harness.window.WebViewJavascriptBridge.callHandler('slowMethod', null, (data, callbackError) => {
        calls++;
        response = data;
        error = callbackError;
    });
    const callbackId = harness.sent[0].message.callbackId;

    for (const callback of [...harness.timers.values()]) {
        callback();
    }
    harness.window.WebViewJavascriptBridge._dispatchMessage(JSON.stringify({
        responseId: callbackId,
        responseData: 'late'
    }));

    assert.equal(calls, 1);
    assert.equal(response, 'late');
    assert.equal(error, null);
    assert.equal(harness.timers.size, 0);
});

test('request serialization failure reports the method name', () => {
    const harness = createHarness();
    const circular = {};
    circular.self = circular;
    let error;

    harness.window.WebViewJavascriptBridge.callHandler('serializeMethod', circular, (data, callbackError) => {
        error = callbackError;
    });

    assert.equal(error.code, 'NATIVE_CALL_FAILED');
    assert.equal(error.handlerName, 'serializeMethod');
});

test('response serialization failure returns a named error', () => {
    const harness = createHarness();
    harness.window.WebViewJavascriptBridge.registerHandler('work', (data, respond) => {
        const circular = {};
        circular.self = circular;
        respond(circular);
    });

    harness.window.WebViewJavascriptBridge._dispatchMessage(JSON.stringify({
        handlerName: 'work',
        callbackId: 'JAVA_3'
    }));

    assert.equal(harness.responses[0].message.error.code, 'RESPONSE_SERIALIZATION_FAILED');
    assert.equal(harness.responses[0].message.error.handlerName, 'work');
});

test('Native error is delivered as the second callback argument', () => {
    const harness = createHarness();
    let error;
    harness.window.WebViewJavascriptBridge.callHandler('work', null, (data, callbackError) => {
        error = callbackError;
    });

    harness.window.WebViewJavascriptBridge._dispatchMessage(JSON.stringify({
        responseId: harness.sent[0].message.callbackId,
        error: {code: 'HANDLER_EXCEPTION', handlerName: 'work'}
    }));

    assert.equal(error.handlerName, 'work');
});

test('one-way Native call passes an undefined response callback', () => {
    const harness = createHarness();
    let callbackType = 'not-called';
    harness.window.WebViewJavascriptBridge.registerHandler('notice', (data, respond) => {
        callbackType = typeof respond;
    });

    harness.window.WebViewJavascriptBridge._dispatchMessage(JSON.stringify({
        handlerName: 'notice',
        data: 'payload'
    }));

    assert.equal(callbackType, 'undefined');
});

test('handler response is exactly once', () => {
    const harness = createHarness();
    harness.window.WebViewJavascriptBridge.registerHandler('once', (data, respond) => {
        respond('first');
        respond('second');
    });

    harness.window.WebViewJavascriptBridge._dispatchMessage(JSON.stringify({
        handlerName: 'once',
        callbackId: 'JAVA_4'
    }));

    assert.equal(harness.responses.length, 1);
    assert.equal(harness.responses[0].message.responseData, 'first');
});

test('both Native channels use single-argument payloads without pageId', () => {
    const harness = createHarness();
    harness.window.WebViewJavascriptBridge.registerHandler('work', (data, respond) => {
        respond('ok');
    });

    harness.window.WebViewJavascriptBridge.callHandler('nativeMethod', null, () => {});
    harness.window.WebViewJavascriptBridge._dispatchMessage(JSON.stringify({
        handlerName: 'work',
        callbackId: 'JAVA_5'
    }));

    assert.equal('pageId' in harness.sent[0].message, false);
    assert.equal('pageId' in harness.responses[0].message, false);
});

test('malformed Native messages are contained', () => {
    const harness = createHarness();

    harness.window.WebViewJavascriptBridge._dispatchMessage('{bad json');
    harness.window.WebViewJavascriptBridge._dispatchMessage('null');

    assert.equal(harness.errors.length, 2);
});
