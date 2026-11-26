// Trascrizione con Whisper, eseguita interamente sul dispositivo.
import { pipeline, WhisperTextStreamer, env } from 'https://cdn.jsdelivr.net/npm/@huggingface/transformers@3.5.1';

env.allowLocalModels = false;
env.useBrowserCache = true;

const cache = {};

async function load(model, progress) {
  if (cache[model]) return cache[model];
  const opts = { progress_callback: progress };
  let p;
  if (self.navigator && navigator.gpu) {
    try {
      const adapter = await navigator.gpu.requestAdapter();
      if (adapter) {
        p = await pipeline('automatic-speech-recognition', model, {
          ...opts, device: 'webgpu',
          dtype: { encoder_model: 'fp32', decoder_model_merged: 'q4' },
        });
      }
    } catch (e) { p = null; }
  }
  if (!p) {
    p = await pipeline('automatic-speech-recognition', model, { ...opts, device: 'wasm', dtype: 'q8' });
  }
  cache[model] = p;
  return p;
}

self.onmessage = async ({ data }) => {
  const { audio, model, language } = data;
  try {
    const asr = await load(model, (p) => {
      if (p.status === 'progress' || p.status === 'download') {
        self.postMessage({ type: 'progress', file: p.file, loaded: p.loaded, total: p.total });
      }
    });
    self.postMessage({ type: 'ready' });

    let partial = '';
    let streamer;
    try {
      streamer = new WhisperTextStreamer(asr.tokenizer, {
        skip_prompt: true,
        callback_function: (t) => { partial += t; self.postMessage({ type: 'partial', text: partial }); },
        on_chunk_end: () => { partial += ' '; },
      });
    } catch (e) { streamer = undefined; }

    const opts = { task: 'transcribe', chunk_length_s: 30, stride_length_s: 5, return_timestamps: false };
    if (language) opts.language = language;
    if (streamer) opts.streamer = streamer;

    const out = await asr(audio, opts);
    const text = Array.isArray(out) ? out.map((o) => o.text).join(' ') : out.text;
    self.postMessage({ type: 'done', text: (text || partial).replace(/\s+/g, ' ') });
  } catch (e) {
    self.postMessage({ type: 'error', message: (e && e.message) || String(e) });
  }
};
