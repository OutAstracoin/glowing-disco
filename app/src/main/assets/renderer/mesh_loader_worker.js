/*
 * Dedicated Web Worker for streaming large WebAssembly mesh packages off the UI thread.
 * Supports assets up to 250 MB with single-allocation assembly, stall timeout,
 * throttled progress reporting, and zero-copy Transferable ArrayBuffer handoff.
 */
(function () {
  'use strict';

  var MAX_ASSET_BYTES = 250 * 1024 * 1024;
  var STALL_TIMEOUT_MS = 18000;
  var PROGRESS_INTERVAL_MS = 65;

  var activeController = null;
  var activeXhr = null;
  var stallTimer = null;

  function clearStallTimer() {
    if (stallTimer !== null) {
      clearTimeout(stallTimer);
      stallTimer = null;
    }
  }

  function armStallTimer(onTimeout) {
    clearStallTimer();
    stallTimer = setTimeout(onTimeout, STALL_TIMEOUT_MS);
  }

  function abortActive() {
    clearStallTimer();
    if (activeController) {
      try { activeController.abort(); } catch (_) {}
      activeController = null;
    }
    if (activeXhr) {
      try { activeXhr.abort(); } catch (_) {}
      activeXhr = null;
    }
  }

  function postError(code, message) {
    clearStallTimer();
    self.postMessage({
      type: 'error',
      code: code || 'load_error',
      message: String(message || 'Failed to load mesh asset.')
    });
  }

  function loadWithFetch(url, expectedSize) {
    var controller = typeof AbortController === 'function' ? new AbortController() : null;
    activeController = controller;
    var timedOut = false;

    armStallTimer(function () {
      timedOut = true;
      abortActive();
      postError('timeout', 'Mesh archive download timed out.');
    });

    self.postMessage({
      type: 'progress',
      loaded: 0,
      total: expectedSize || 0,
      value: 0,
      stage: 'streaming'
    });

    var fetchOpts = controller ? { signal: controller.signal, cache: 'no-store' } : { cache: 'no-store' };
    return fetch(url, fetchOpts).then(function (response) {
      if (!response.ok) {
        throw new Error('HTTP ' + response.status + ' while loading ' + url);
      }

      var headerLen = Number(response.headers.get('content-length')) || 0;
      var total = headerLen > 0 ? headerLen : (Number(expectedSize) || 0);
      if (total > MAX_ASSET_BYTES) {
        throw new Error('Mesh archive exceeds 250 MB limit.');
      }

      if (!response.body || typeof response.body.getReader !== 'function') {
        return response.arrayBuffer().then(function (buffer) {
          if (buffer.byteLength === 0) {
            throw new Error('Mesh archive response was empty.');
          }
          if (buffer.byteLength > MAX_ASSET_BYTES) {
            throw new Error('Mesh archive exceeds 250 MB limit.');
          }
          clearStallTimer();
          activeController = null;
          self.postMessage({
            type: 'complete',
            url: url,
            total: buffer.byteLength,
            buffer: buffer
          }, [buffer]);
        });
      }

      var reader = response.body.getReader();
      var fixedBuffer = total > 0 ? new Uint8Array(total) : null;
      var chunks = fixedBuffer ? null : [];
      var loaded = 0;
      var lastEmitTime = 0;
      var lastEmitRatio = -1;

      function emitProgress(force) {
        var now = Date.now();
        var ratio = total > 0 ? Math.min(1, loaded / total) : 0;
        if (!force && now - lastEmitTime < PROGRESS_INTERVAL_MS && Math.abs(ratio - lastEmitRatio) < 0.02) {
          return;
        }
        lastEmitTime = now;
        lastEmitRatio = ratio;
        self.postMessage({
          type: 'progress',
          loaded: loaded,
          total: total,
          value: ratio,
          stage: 'streaming'
        });
      }

      function pump() {
        return reader.read().then(function (result) {
          if (timedOut) return;
          if (result.done) {
            clearStallTimer();
            activeController = null;
            if (loaded === 0) {
              throw new Error('Mesh archive response was empty.');
            }
            var finalBuffer;
            if (fixedBuffer && loaded === fixedBuffer.byteLength) {
              finalBuffer = fixedBuffer.buffer;
            } else if (fixedBuffer) {
              finalBuffer = fixedBuffer.slice(0, loaded).buffer;
            } else {
              var merged = new Uint8Array(loaded);
              var offset = 0;
              for (var i = 0; i < chunks.length; i++) {
                merged.set(chunks[i], offset);
                offset += chunks[i].byteLength;
              }
              chunks = null;
              finalBuffer = merged.buffer;
            }
            emitProgress(true);
            self.postMessage({
              type: 'complete',
              url: url,
              total: finalBuffer.byteLength,
              buffer: finalBuffer
            }, [finalBuffer]);
            return;
          }

          var value = result.value;
          if (value && value.byteLength > 0) {
            var nextLoaded = loaded + value.byteLength;
            if (nextLoaded > MAX_ASSET_BYTES) {
              try { reader.cancel(); } catch (_) {}
              throw new Error('Mesh archive exceeds 250 MB limit.');
            }
            armStallTimer(function () {
              timedOut = true;
              try { reader.cancel(); } catch (_) {}
              abortActive();
              postError('timeout', 'Mesh archive stream stalled.');
            });
            if (fixedBuffer && nextLoaded <= fixedBuffer.byteLength) {
              fixedBuffer.set(value, loaded);
            } else {
              if (fixedBuffer) {
                chunks = [fixedBuffer.slice(0, loaded)];
                fixedBuffer = null;
              }
              chunks.push(value);
            }
            loaded = nextLoaded;
            emitProgress(false);
          }
          return pump();
        });
      }

      return pump();
    }).catch(function (err) {
      if (timedOut) return;
      if (err && err.name === 'AbortError') return;
      throw err;
    });
  }

  function loadWithXhr(url, expectedSize) {
    var xhr = new XMLHttpRequest();
    activeXhr = xhr;
    var timedOut = false;
    var lastEmitTime = 0;
    var lastEmitRatio = -1;

    armStallTimer(function () {
      timedOut = true;
      abortActive();
      postError('timeout', 'Mesh archive download timed out.');
    });

    xhr.open('GET', url, true);
    xhr.responseType = 'arraybuffer';
    xhr.onprogress = function (event) {
      if (timedOut) return;
      armStallTimer(function () {
        timedOut = true;
        abortActive();
        postError('timeout', 'Mesh archive stream stalled.');
      });
      var loaded = event.loaded || 0;
      var total = event.total || Number(expectedSize) || 0;
      if (loaded > MAX_ASSET_BYTES || total > MAX_ASSET_BYTES) {
        abortActive();
        postError('size_limit', 'Mesh archive exceeds 250 MB limit.');
        return;
      }
      var ratio = total > 0 ? Math.min(1, loaded / total) : 0;
      var now = Date.now();
      if (now - lastEmitTime < PROGRESS_INTERVAL_MS && Math.abs(ratio - lastEmitRatio) < 0.02) {
        return;
      }
      lastEmitTime = now;
      lastEmitRatio = ratio;
      self.postMessage({
        type: 'progress',
        loaded: loaded,
        total: total,
        value: ratio,
        stage: 'streaming'
      });
    };
    xhr.onerror = function () {
      if (timedOut) return;
      activeXhr = null;
      postError('network', 'Network error while loading ' + url);
    };
    xhr.onload = function () {
      if (timedOut) return;
      activeXhr = null;
      clearStallTimer();
      if (xhr.status === 200 || xhr.status === 206 || xhr.status === 304 || (xhr.status === 0 && xhr.response)) {
        var buffer = xhr.response;
        if (!buffer || buffer.byteLength === 0) {
          postError('empty', 'Mesh archive response was empty.');
          return;
        }
        if (buffer.byteLength > MAX_ASSET_BYTES) {
          postError('size_limit', 'Mesh archive exceeds 250 MB limit.');
          return;
        }
        self.postMessage({
          type: 'complete',
          url: url,
          total: buffer.byteLength,
          buffer: buffer
        }, [buffer]);
      } else {
        postError('http', 'HTTP ' + xhr.status + ' while loading ' + url);
      }
    };
    xhr.send(null);
  }

  self.onmessage = function (event) {
    var msg = event && event.data ? event.data : {};
    if (msg.type === 'abort') {
      abortActive();
      return;
    }
    if (msg.type === 'load') {
      abortActive();
      var url = String(msg.url || '');
      if (!url || url.indexOf('/renderer/') !== 0 || url.indexOf('..') !== -1) {
        postError('invalid_url', 'Rejected invalid renderer asset path.');
        return;
      }
      var expectedSize = Number(msg.expectedSize) || 0;
      if (typeof fetch === 'function') {
        loadWithFetch(url, expectedSize).catch(function (err) {
          var message = err && err.message ? err.message : String(err);
          if (/exceeds 250 MB/i.test(message)) {
            postError('size_limit', message);
          } else if (/was empty/i.test(message)) {
            postError('empty', message);
          } else if (typeof XMLHttpRequest === 'function') {
            loadWithXhr(url, expectedSize);
          } else {
            postError('network', message);
          }
        });
      } else if (typeof XMLHttpRequest === 'function') {
        loadWithXhr(url, expectedSize);
      } else {
        postError('unsupported', 'Neither fetch nor XMLHttpRequest is available in worker.');
      }
    }
  };
})();
