// Trascrizione con Whisper, eseguita interamente sul dispositivo.
// Obiettivo: testo fedele, parola per parola, senza correzioni.
import { pipeline, WhisperTextStreamer, env } from 'https://cdn.jsdelivr.net/npm/@huggingface/transformers@3.5.1';

env.allowLocalModels = false;
env.useBrowserCache = true;

let current = { name: null, pipe: null };

const DTYPE_WASM = {
  'onnx-community/whisper-large-v3-turbo': { encoder_model: 'q8', decoder_model_merged: 'q8' },
  'onnx-community/whisper-small': { encoder_model: 'fp32', decoder_model_merged: 'q8' },
  'onnx-community/whisper-base': { encoder_model: 'fp32', decoder_model_merged: 'q8' },
};

async function load(model, progress) {
  if (current.name === model) return current.pipe;
  // libera la memoria del modello precedente
  if (current.pipe) { try { await current.pipe.dispose(); } catch (e) {} current = { name: null, pipe: null }; }

  const opts = { progress_callback: progress };
  let p = null;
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
    try {
      p = await pipeline('automatic-speech-recognition', model, { ...opts, device: 'wasm', dtype: DTYPE_WASM[model] || 'q8' });
    } catch (e) {
      p = await pipeline('automatic-speech-recognition', model, { ...opts, device: 'wasm', dtype: 'q8' });
    }
  }
  current = { name: model, pipe: p };
  return p;
}

self.onmessage = async ({ data }) => {
  const { audio, model, language, duration } = data;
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

    // Decodifica deterministica (nessuna "fantasia"), solo trascrizione, niente traduzione.
    const opts = { task: 'transcribe', return_timestamps: false, do_sample: false, temperature: 0 };
    // Gli audio fino a 30 s vengono analizzati interi (più precisi);
    // quelli più lunghi a blocchi di 30 s con 5 s di sovrapposizione per non perdere parole ai bordi.
    if (!duration || duration > 29.5) { opts.chunk_length_s = 30; opts.stride_length_s = 5; }
    if (language) opts.language = language;
    if (streamer) opts.streamer = streamer;

    const out = await asr(audio, opts);
    const text = Array.isArray(out) ? out.map((o) => o.text).join(' ') : out.text;
    self.postMessage({ type: 'done', text: (text || partial).replace(/[ \t]+/g, ' ').trim() });
  } catch (e) {
    self.postMessage({ type: 'error', message: (e && e.message) || String(e) });
  }
};
