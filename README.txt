# Quantum Composer

An Android app for building quantum circuits by dragging and dropping gates. It generates the Qiskit code and shows the measurement probabilities.

## Features
- Drag-and-drop gates in the style of IBM Quantum Composer (H, X, CX, CCX, SWAP, RX, RY, RZ and more)
- Qiskit code generated as you build, with a Copy button
- Probability graph from Qiskit Aer (1024 shots)
- Add or remove qubits (up to 8), and edit or delete placed gates

## Tech stack
- **App:** Kotlin, Jetpack Compose
- **Backend:** Python, FastAPI, Qiskit, Qiskit Aer

## How it works
The app sends the circuit to the Python backend. Qiskit Aer simulates it and returns the probabilities, which the app draws as a graph.

## How to run

### 1. Start the backend (macOS/Linux)
```bash
cd backend
python3 -m venv venv
source venv/bin/activate
pip install -r requirements.txt
uvicorn main:app --host 0.0.0.0 --port 8000
```

### 2. Run the app
1. Open the project folder in Android Studio and wait for the Gradle sync.
2. Select an emulator and press **Run**.

On a real phone, change `SERVER` in `MainActivity.kt` to your computer's IP address (same Wi-Fi).

## Try it
Drag **H** onto `q[0]`, then **CX** onto `q[0]`. The graph shows `|00>` and `|11>` (with extra zeros for unused qubits) at about 50% each. This is entanglement.

