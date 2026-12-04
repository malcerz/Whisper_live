# Whisper Benchmark 0.1.1 (gałąź benchmark)
Oddzielne APK i identyfikatory pakietu, bez ingerencji w produkcyjne Whisper Live. GitHub Actions publikuje podpisane APK jako Artifacts i osobne Pre-releases z tagiem bench-vX.Y.Z (nie produkcyjne Releases). Dostępne są tylko warianty, które udało się zbudować i podpisać. Każdy backend ma osobne APK, aby crash eksperymentalnego sterownika nie blokował testu CPU.
- cpu: standardowy GGML ARM64.
- cpuopt: ARMv8.2 dotprod + fp16, KleidiAI (oba telefony).
- snapcpu: ARMv8.6 i8mm + KleidiAI (Edge 50 Ultra; nie instalować na starszym CPU bez i8mm).
- vulkan: GPU + CPU (oba telefony).
- opencl: systemowy sterownik OpenCL (głównie Adreno; zależne od udostępnienia biblioteki przez OEM).
- hexagon: eksperymentalny GGML HTP (Qualcomm, nie MediaTek). SDK z kontenera toolchain. Skels wymagają działającego FastRPC na telefonie.
- mtk: LiteRT/NeuroPilot, **tylko enkoder**, model Whisper Tiny AOT MT6878. Pobierz whisper_tiny_30s_f32_MediaTek_MT6878.tflite z https://huggingface.co/litert-community/whisper-tiny/tree/main i wybierz dodatkowo GGML Tiny do przygotowania mel. Runtime OEM może wymagać dodatkowych bibliotek. Samo żądanie NPU nie stanowi dowodu rzeczywistego offloadu. Nie porównuj wyniku encode z pełną transkrypcją GGML.
## Aktualizacje
Każdy wariant sprawdza własne APK przy starcie i na żądanie. Aktualizator wybiera najwyższą wersję bench-vX.Y.Z zawierającą odpowiedni asset, ignorując produkcyjne wydania i inne warianty. Weryfikuje pakiet, versionCode, versionName, podpis i SHA-256, jeżeli dostępne. Instalacja po potwierdzeniu Androida. Wybrane pliki są zapamiętywane przez trwałe uprawnienia SAF, a ustawienia przez SharedPreferences. Pierwszą wersję z aktualizatorem należy zainstalować ręcznie.

## Test
Wybierz ten sam GGML (np. small-q8_0), ten sam plik audio i limit 120 s, 6 wątków. Odłącz ładowarkę, zachowaj jasność ekranu, schłodź telefon między testami. Raport można udostępnić jako tekst. Pomiar energii dotyczy całego urządzenia z BatteryManager (nie samego SoC), bez odejmowania idle. Brak danych lub ładowanie = N/D. Model i dekodowanie wejścia poza czasem inferencji. Każdy wariant GGML przetwarza identyczne niezależne bloki 30 s, bez overlap. NPU testuje osobno 30 s mel wielokrotnie. 
