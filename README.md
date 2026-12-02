<p align="center">
  <img src="src/main/resources/logo.png" alt="Brief Logo" width="128">
</p>

<h1 align="center">Brief</h1>

<p align="center">
  <strong>An open-source, fully local lecture transcription & study notes app for university students, professors, and researchers.</strong>
</p>

<p align="center">
  <a href="#-product-vision">Vision</a> •
  <a href="#-core-principles">Principles</a> •
  <a href="#-presentation-video">Demo Video</a> •
  <a href="#-step-by-step-build-guide">Build Guide</a> •
  <a href="#-license">License</a>
</p>

---

## 🎬 Presentation Video

[Presentation Video](https://github.com/giannifloriddia/Brief/issues/1#issue-5510536520)

<br>

<p align="center">
  <img src="Screenshot%202026-08-08%20at%2015.34.45.png" alt="Main Screen" width="100%">
</p>

## 🌟 Product Vision

Brief is a cross-platform desktop and mobile app focused on turning long university lectures into clean transcripts and useful study summaries, without sending data to the cloud. 

The app should be simple: upload audio, transcribe locally with Whisper, then summarize locally with Gemma or another selected model, and export everything cleanly.

## ✨ Core Principles

- **Local first:** Audio, transcripts, and summaries stay on the device.
- **Lecture focused:** Optimized for classes, seminars, office hours, and research talks.
- **One app only:** No web dependency, no cloud lock-in, no separate companion services.
- **Open source:** Transparent architecture, model choices, and privacy behavior.
- **Cross-platform:** One codebase that runs on macOS, Windows, Linux.
- **European language first:** Optimized for European languages and variants (e.g., European Portuguese).
- **Flexible inference:** Support MLX and other local backends. MLX options appear only on Apple Silicon Macs.
- **Always-fresh models:** Model lists are discovered live from the HuggingFace Hub, so newly released Whisper/Gemma models show up automatically - no app update needed.

---

## 🛠️ Prerequisites for Building Locally

To build Brief from scratch, you will need the following installed on your machine:

1. **Java Development Kit (JDK) 21**
   - **Mac:** `brew install openjdk@21`
   - **Windows:** Download from [Adoptium](https://adoptium.net/) or use `winget install Microsoft.OpenJDK.21`
   - **Linux:** `sudo apt install openjdk-21-jdk`
2. **Python 3.11 - 3.13**
   - The build automatically prefers `python3.13` / `python3.12` / `python3.11` if available, because the native ML dependencies (PyAV, CTranslate2, MLX) do not yet ship wheels for the very newest Python releases.
   - **Mac:** `brew install python@3.12`
   - **Windows:** Download from [Python.org](https://python.org) (the `py` launcher is used to pick the best version)
   - **Linux:** `sudo apt install python3 python3-pip python3-venv`
3. **Git**
   - Needed to clone the repository.

---

## 💻 Step-by-Step Build Guide

### 1. Clone the repository
```bash
git clone https://github.com/giannifloriddia/Brief.git
cd Brief
```

### 2. Setup the Python ML Engine (Automatic)
Brief relies on a Python bridge for local Whisper and LLM inference. The `venv` and its dependencies are created **automatically** by Gradle the first time you run or package the app (via the `setupPythonEngineVenv` task). This works on macOS, Windows, and Linux: MLX dependencies are installed only on Apple Silicon (via environment markers in `requirements.txt`), so the same requirements file is safe on every OS.

> **Windows/Linux note:** `llama-cpp-python` compiles from source on these platforms, so a C/C++ toolchain is required (Visual Studio Build Tools with MSVC on Windows, or `gcc`/`build-essential` on Linux).

If you prefer to set it up manually (e.g., to iterate on the Python engine outside Gradle):

> **Important:** create the venv with Python 3.11 - 3.13, not whatever `python3` points to. On very new interpreters (e.g. 3.15) PyAV has no prebuilt wheels and the install fails in a long pip backtracking loop. The Gradle build picks a suitable interpreter automatically; manual setup does not.
>
> Also delete any existing venv before switching interpreters: `rm -rf venv`. Re-creating a venv with a different Python on top of an old one leaves broken symlinks.

**Mac / Linux:**
```bash
python3.13 -m venv venv        # or python3.12 / python3.11
source venv/bin/activate
pip install -r python_engine/requirements.txt
```

**Windows:**
```powershell
py -3.12 -m venv venv
.\venv\Scripts\activate
pip install -r python_engine/requirements.txt
```

### 3. Run the App Locally (Development)
You can run the app instantly via Gradle:
```bash
# On Mac/Linux
./gradlew run

# On Windows
gradlew.bat run
```

### 4. Build Standalone Installers (.app, .dmg, .exe, .msi, .deb)
To package Brief into a native installer for your current operating system, run:
```bash
# On Mac/Linux
./gradlew packageDistributionForCurrentOS

# On Windows
gradlew.bat packageDistributionForCurrentOS

#If that does not work, try:
# On Mac/Linux
./gradlew createDistributable

#On Windows
gradlew.bat createDistributable

```
Once the build completes, your standalone installer (e.g., `Brief.dmg` on Mac or `Brief.msi` on Windows) will be located inside the `build/compose/binaries/main/` folder!

**Good News:** The build system is now fully automated to bundle your localized Python environment directly into the generated installer. Your `.dmg` or `.exe` will be a true standalone application that you can distribute anywhere without requiring users to install Python!

The packaging tasks automatically:
1. Set up the `venv` and install `python_engine/requirements.txt` (first run only).
2. Build the standalone `bridge` binary with PyInstaller (only when `python_engine` sources change).
3. Copy it into the app resources bundled inside the installer.

To skip the Python engine bundling (e.g., for a quick UI-only test build), run:
```bash
./gradlew packageDistributionForCurrentOS -Pbrief.skipPythonEngine=true
```

---

## 🤝 Contributing

We welcome contributions! Please see our [CONTRIBUTING.md](CONTRIBUTING.md) for details on how to get started.

## 📄 License

This project is licensed under the **GNU AGPLv3 License** - see the [LICENSE](LICENSE) file for details.
