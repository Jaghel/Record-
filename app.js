const $ = id => document.getElementById(id);
let url;
$('file').onchange = () => { $('go').disabled = !$('file').files.length; };

$('go').onclick = async () => {
  const f = $('file').files[0];
  const say = t => $('status').textContent = t;
  $('go').disabled = true; $('save').hidden = $('player').hidden = true;
  try {
    say('عم نقرا الصوت...');
    const AC = window.AudioContext || window.webkitAudioContext;
    const ctx = new AC();
    const input = await ctx.decodeAudioData(await f.arrayBuffer());
    ctx.close();
    say('عم ننضّف الصوت...');
    const rate = 44100;
    const off = new OfflineAudioContext(1, Math.ceil(input.duration * rate), rate);
    const src = off.createBufferSource(); src.buffer = input;
    let node = src;
    const add = n => { node.connect(n); node = n; };
    const filter = (type, freq, gain = 0, q = 0.7) => {
      const b = off.createBiquadFilter();
      b.type = type; b.frequency.value = freq; b.gain.value = gain; b.Q.value = q; add(b);
    };
    if ($('rumble').checked) { filter('highpass', 85); filter('notch', 50, 0, 8); }
    if ($('hiss').checked) filter('lowpass', 9000);
    filter('peaking', 3000, Number($('clarity').value), 1);
    if ($('level').checked) {
      const c = off.createDynamicsCompressor();
      c.threshold.value = -24; c.ratio.value = 4; c.attack.value = 0.005; c.release.value = 0.25; add(c);
    }
    node.connect(off.destination); src.start();
    const data = (await off.startRendering()).getChannelData(0);
    gate(data, rate, Number($('gate').value));
    normalize(data);
    const blob = await encode(data, rate, say);
    if (url) URL.revokeObjectURL(url);
    url = URL.createObjectURL(blob);
    $('player').src = url; $('player').hidden = false;
    $('save').href = url; $('save').download = f.name.replace(/\.[^.]+$/, '') + '-clean.mp3';
    $('save').hidden = false;
    say('جاهز ✅ الحجم: ' + (blob.size / 1048576).toFixed(1) + ' MB');
  } catch (e) {
    say('ما زبط: الملف كبير أو صيغته مو مدعومة. (' + e.message + ')');
  }
  $('go').disabled = false;
};

function gate(d, rate, level) {
  if (!level) return;
  const win = Math.round(rate * 0.02), limit = level * 0.002;
  let g = 1;
  for (let i = 0; i < d.length; i += win) {
    const end = Math.min(i + win, d.length);
    let sum = 0;
    for (let j = i; j < end; j++) sum += d[j] * d[j];
    const target = Math.sqrt(sum / (end - i)) < limit ? 0.15 : 1;
    for (let j = i; j < end; j++) { g += (target - g) * 0.005; d[j] *= g; }
  }
}

function normalize(d) {
  let peak = 0;
  for (const v of d) peak = Math.max(peak, Math.abs(v));
  if (peak < 0.001) return;
  const k = 0.95 / peak;
  for (let i = 0; i < d.length; i++) d[i] *= k;
}

async function encode(d, rate, say) {
  const enc = new lamejs.Mp3Encoder(1, rate, 96), out = [], n = 1152;
  for (let i = 0, c = 0; i < d.length; i += n, c++) {
    const s = d.subarray(i, i + n), pcm = new Int16Array(s.length);
    for (let j = 0; j < s.length; j++) pcm[j] = Math.max(-1, Math.min(1, s[j])) * 32767;
    const mp3 = enc.encodeBuffer(pcm);
    if (mp3.length) out.push(new Uint8Array(mp3));
    if (c % 400 === 0) {
      say('تحويل MP3: ' + Math.round(i / d.length * 100) + '%');
      await new Promise(r => setTimeout(r));
    }
  }
  out.push(new Uint8Array(enc.flush()));
  return new Blob(out, { type: 'audio/mpeg' });
}
