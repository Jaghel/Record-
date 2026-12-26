import ctypes, os, socket, subprocess, sys, threading, time, wave, datetime
from pathlib import Path
import tkinter as tk
from tkinter import filedialog, messagebox
import numpy as np
import soundcard as sc
import imageio_ffmpeg

try:
    ctypes.windll.shcore.SetProcessDpiAwareness(2)
except Exception:
    pass

FFMPEG = imageio_ffmpeg.get_ffmpeg_exe()
OUT = Path.home() / "Videos" / "ScreenRecorder"
RATE = 48000
NOWIN = getattr(subprocess, "CREATE_NO_WINDOW", 0)
MIC_FILTER = "highpass=f=85,afftdn=nf=-25"
VOICE = "equalizer=f=3000:t=q:w=1:g=3,dynaudnorm,alimiter=limit=0.95"


def ffmpeg(*args):
    r = subprocess.run([FFMPEG, "-y", *map(str, args)], capture_output=True, creationflags=NOWIN)
    if r.returncode:
        raise RuntimeError(r.stderr.decode(errors="ignore")[-600:])


class Recorder:
    def start(self, clean, video=True):
        OUT.mkdir(parents=True, exist_ok=True)
        self.clean = clean
        self.has_video = video
        self.proc = None
        self.base = OUT / datetime.datetime.now().strftime("%Y-%m-%d_%H-%M-%S")
        self.video = Path(f"{self.base}_video.mp4")
        self.mic_wav = Path(f"{self.base}_mic.wav")
        self.sys_wav = Path(f"{self.base}_sys.wav")
        self.stop_flag = threading.Event()
        self.errors = []
        mic = sc.default_microphone()
        loop = sc.get_microphone(id=str(sc.default_speaker().name), include_loopback=True)
        if video:
            self.proc = subprocess.Popen(
                [FFMPEG, "-y", "-f", "gdigrab", "-framerate", "30", "-i", "desktop",
                 "-vf", "crop=trunc(iw/2)*2:trunc(ih/2)*2", "-c:v", "libx264",
                 "-preset", "veryfast", "-crf", "26", "-pix_fmt", "yuv420p", str(self.video)],
                stdin=subprocess.PIPE, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL,
                creationflags=NOWIN)
        self.threads = [threading.Thread(target=self.capture, args=(d, p), daemon=True)
                        for d, p in ((mic, self.mic_wav), (loop, self.sys_wav))]
        for t in self.threads:
            t.start()

    def capture(self, device, path):
        ctypes.windll.ole32.CoInitializeEx(None, 0)
        try:
            with wave.open(str(path), "wb") as w, device.recorder(samplerate=RATE, channels=2) as rec:
                w.setnchannels(2); w.setsampwidth(2); w.setframerate(RATE)
                start, written = time.monotonic(), 0
                while not self.stop_flag.is_set():
                    data = rec.record(numframes=RATE // 10)
                    gap = int((time.monotonic() - start) * RATE) - written - len(data)
                    if gap > RATE // 2:  # keep tracks in sync during silence
                        w.writeframes(bytes(gap * 4)); written += gap
                    w.writeframes((np.clip(data, -1, 1) * 32767).astype(np.int16).tobytes())
                    written += len(data)
        except Exception as e:
            self.errors.append(str(e))

    def stop(self, mp3, keep_video):
        self.stop_flag.set()
        for t in self.threads:
            t.join(5)
        if self.proc:
            try:
                self.proc.communicate(b"q", timeout=20)
            except subprocess.TimeoutExpired:
                self.proc.kill()
        if self.errors:
            raise RuntimeError("مشكلة بالصوت: " + self.errors[0])
        mic = f"[1:a]{MIC_FILTER}[m]" if self.clean else "[1:a]anull[m]"
        if not self.has_video:
            ffmpeg("-i", self.mic_wav, "-i", self.sys_wav, "-filter_complex",
                   f"{mic.replace('[1:a]', '[0:a]')};[m][1:a]amix=inputs=2:duration=longest:normalize=0,{VOICE}[a]",
                   "-map", "[a]", "-c:a", "libmp3lame", "-b:a", "96k", f"{self.base}.mp3")
            self.mic_wav.unlink(missing_ok=True)
            self.sys_wav.unlink(missing_ok=True)
            return
        final = f"{self.base}.mp4"
        ffmpeg("-i", self.video, "-i", self.mic_wav, "-i", self.sys_wav, "-filter_complex",
               f"{mic};[m][2:a]amix=inputs=2:duration=longest:normalize=0,{VOICE}[a]",
               "-map", "0:v", "-map", "[a]", "-c:v", "copy", "-c:a", "aac", "-b:a", "128k",
               "-ar", RATE, final)
        if mp3 or not keep_video:
            ffmpeg("-i", final, "-vn", "-c:a", "libmp3lame", "-b:a", "96k", f"{self.base}.mp3")
        for p in (self.video, self.mic_wav, self.sys_wav):
            p.unlink(missing_ok=True)
        if not keep_video:
            Path(final).unlink()


AUDIO_ARG = "--audio" in sys.argv
server = socket.socket()
try:
    server.bind(("127.0.0.1", 47653))
    server.listen()
except OSError:
    try:
        with socket.create_connection(("127.0.0.1", 47653), 2) as c:
            c.sendall(b"audio" if AUDIO_ARG else b"show")
    except OSError:
        pass
    sys.exit()

root = tk.Tk()
root.title("مسجّل الشاشة")
root.attributes("-topmost", True)
root.resizable(False, False)
rec, recording = Recorder(), False
clean = tk.BooleanVar(value=True)
mp3 = tk.BooleanVar(value=True)
keep = tk.BooleanVar(value=True)
status = tk.StringVar(value="جاهز  (F9)")


def done(error):
    button.config(state="normal", text="⏺ تسجيل الشاشة", bg="#e53350")
    audio_button.config(state="normal", text="🎙 تسجيل صوتي", bg="#e53350")
    dot.config(text="🎙", bg="#e53350")
    status.set("صار خطأ" if error else "انحفظ ✅")
    if error:
        messagebox.showerror("خطأ", error)


def finish(want_mp3, want_video):
    try:
        rec.stop(want_mp3, want_video)
        root.after(0, done, None)
    except Exception as e:
        root.after(0, done, str(e))


def toggle(video=True):
    global recording
    if str(button["state"]) == "disabled":
        return
    if not recording:
        try:
            rec.start(clean.get(), video)
        except Exception as e:
            messagebox.showerror("خطأ", str(e))
            return
        recording = True
        (button if video else audio_button).config(text="⏹ توقيف", bg="#444")
        (audio_button if video else button).config(state="disabled" if video else "normal")
        if not video:
            button.config(text="⏹ توقيف", bg="#444")
        dot.config(text="⏹", bg="#444")
        status.set("عم يسجّل الشاشة..." if video else "عم يسجّل الصوت...")
    else:
        recording = False
        button.config(state="disabled")
        audio_button.config(state="disabled")
        dot.config(text="⏳")
        status.set("عم نجهّز الملف...")
        threading.Thread(target=finish, args=(mp3.get(), keep.get())).start()


def toggle_audio():
    toggle(video=False)


def listen():
    while True:
        conn, _ = server.accept()
        with conn:
            msg = conn.recv(16)
        root.after(0, toggle_audio if msg == b"audio" else root.deiconify)


def make_shortcut():
    frozen = getattr(sys, "frozen", False)
    target = sys.executable
    args = "--audio" if frozen else f'"{Path(__file__).resolve()}" --audio'
    q = lambda t: "'" + str(t).replace("'", "''") + "'"
    script = ("$d=[Environment]::GetFolderPath('Desktop');"
              "$s=(New-Object -ComObject WScript.Shell).CreateShortcut((Join-Path $d 'Audio Record.lnk'));"
              f"$s.TargetPath={q(target)};$s.Arguments={q(args)};$s.Save()")
    r = subprocess.run(["powershell", "-NoProfile", "-Command", script],
                       capture_output=True, creationflags=NOWIN)
    status.set("انعملت الأيقونة على سطح المكتب ✅" if r.returncode == 0 else "ما زبطت الأيقونة")


def mini_icon():
    win = tk.Toplevel(root)
    win.overrideredirect(True)
    win.attributes("-topmost", True)
    win.geometry(f"+{win.winfo_screenwidth() - 90}+{win.winfo_screenheight() // 2}")
    label = tk.Label(win, text="🎙", bg="#e53350", fg="white", font=("Segoe UI Emoji", 20), width=3)
    label.pack()
    pos = {}

    def press(e):
        pos.update(x=e.x_root - win.winfo_x(), y=e.y_root - win.winfo_y(), start=(e.x_root, e.y_root), moved=False)

    def drag(e):
        if abs(e.x_root - pos["start"][0]) + abs(e.y_root - pos["start"][1]) > 5:
            pos["moved"] = True
            win.geometry(f"+{e.x_root - pos['x']}+{e.y_root - pos['y']}")

    label.bind("<ButtonPress-1>", press)
    label.bind("<B1-Motion>", drag)
    label.bind("<ButtonRelease-1>", lambda e: None if pos["moved"] else toggle_audio())
    label.bind("<Button-3>", lambda e: root.deiconify())  # right click: main window
    return label


def convert():
    f = filedialog.askopenfilename(filetypes=[("فيديو", "*.mp4 *.mov *.mkv *.webm")])
    if not f:
        return
    target = str(Path(f).with_suffix(".mp3"))
    try:
        ffmpeg("-i", f, "-vn", "-af", f"{MIC_FILTER},{VOICE}", "-c:a", "libmp3lame", "-b:a", "96k", target)
        status.set("انعمل ملف MP3 ✅")
    except Exception as e:
        messagebox.showerror("خطأ", str(e))


def hotkey():
    down = False
    while True:
        now = bool(ctypes.windll.user32.GetAsyncKeyState(0x78) & 0x8000)  # F9
        if now and not down:
            root.after(0, toggle)
        down = now
        time.sleep(0.05)


def close():
    if recording or str(button["state"]) == "disabled":
        messagebox.showwarning("انتبه", "وقّف التسجيل واستنى الحفظ أولاً")
    else:
        root.destroy()


button = tk.Button(root, text="⏺ تسجيل الشاشة", command=toggle, bg="#e53350", fg="white",
                   font=("Segoe UI", 18, "bold"), width=12)
button.pack(padx=10, pady=8)
audio_button = tk.Button(root, text="🎙 تسجيل صوتي", command=toggle_audio, bg="#e53350", fg="white",
                         font=("Segoe UI", 18, "bold"), width=12)
audio_button.pack(padx=10, pady=4)
dot = mini_icon()
tk.Button(root, text="اعمل أيقونة تسجيل على سطح المكتب", command=make_shortcut).pack(pady=4)
tk.Label(root, textvariable=status).pack()
for text, var in (("عزل ضجيج المايك", clean), ("احفظ كمان MP3", mp3), ("احتفظ بالفيديو", keep)):
    tk.Checkbutton(root, text=text, variable=var).pack(anchor="e", padx=10)
tk.Button(root, text="حوّل فيديو إلى MP3", command=convert).pack(pady=4)
tk.Button(root, text="افتح مجلد التسجيلات",
          command=lambda: (OUT.mkdir(parents=True, exist_ok=True), __import__("os").startfile(OUT))).pack(pady=4)
root.protocol("WM_DELETE_WINDOW", close)
threading.Thread(target=hotkey, daemon=True).start()
threading.Thread(target=listen, daemon=True).start()
if AUDIO_ARG:
    root.iconify()
    root.after(300, toggle_audio)
root.mainloop()
