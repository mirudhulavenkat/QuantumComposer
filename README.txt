1. Backend (in the backend folder):
   pip install -r requirements.txt
   uvicorn main:app --host 0.0.0.0 --port 8000
2. Android Studio: File > Open > select the QuantumComposer folder, wait for Gradle sync, press Run.
Real phone: change SERVER in MainActivity.kt to http://<computer IP>:8000 (same Wi-Fi).
