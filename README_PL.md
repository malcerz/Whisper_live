# Whisper Live Android v1.2.0

[Pobierz najnowszy podpisany APK](https://github.com/malcerz/Whisper_live/releases/latest)

## Nowość w v1.2.0

- Import audio: przetworzony/całkowity czas audio, czas pracy, średnia prędkość względem czasu rzeczywistego (× RT), prędkość z ostatnich 3 bloków i ETA. Średnia obejmuje przygotowanie modelu; zakładka nie jest liczona podwójnie. ETA pojawia się po pierwszym bloku, jeśli znana jest długość audio.
- Przy uruchomieniu aplikacja sprawdza najnowsze stabilne wydanie GitHub; dostępny jest też przycisk ręcznego sprawdzania. Pobieranie i instalacja wymagają zgody użytkownika. Aktualizator sprawdza nazwę pakietu, wersję, certyfikat podpisu i SHA-256, jeżeli GitHub udostępnia sumę. Nie instaluje wersji debug ani starszych wersji. Do aktualizacji potrzebny jest internet, sama transkrypcja pozostaje offline.

Osobna aplikacja oparta na projekcie Whisper Files / whisper.cpp.

## Funkcje

- przechwytuje dźwięk odtwarzany przez telefon przez Android `AudioPlaybackCapture` (Android 10+),
- nie korzysta z mikrofonu, choć Android wymaga uprawnienia `RECORD_AUDIO` także dla playback capture,
- zapisuje równolegle pełne nagranie WAV 16 kHz mono PCM,
- co ok. 6 s wysyła kolejne porcje do whisper.cpp i dopisuje transkrypcję do TXT,
- 0,6 s overlap + deduplikacja słów na granicach porcji,
- jeżeli model nie nadąża, nagrywanie nie jest zatrzymywane: WAV pozostaje kompletny, a aplikacja sygnalizuje potrzebę pełnej transkrypcji po nagraniu,
- przycisk `Ponownie transkrybuj całe zapisane nagranie` robi dokładniejszy post-pass po WAV w blokach 30 s / overlap 2 s,
- ustawiany czas automatycznego zatrzymania: 1–120 minut,
- foreground service + CPU wake lock + screen wake lock,
- Activity dodatkowo ustawia `FLAG_KEEP_SCREEN_ON`,
- zapis TXT i WAV przez systemowy selektor plików,
- arm64-v8a.

## Nowość w v1.1.0: transkrypcja plików offline

- Wybór plików MP3, M4A, M4B, WAV (także z innych aplikacji poprzez systemowy selektor plików).
- Dekodowanie przez systemowe MediaExtractor/MediaCodec i konwersja do mono 16 kHz.
- Strumieniowe przetwarzanie fragmentów 30 s z zakładką 2 s — bez wczytywania całego audiobooka do RAM i bez tworzenia olbrzymiego tymczasowego WAV.
- Osobna usługa działająca na pierwszym planie, wskaźnik postępu, przerwanie przyciskiem STOP.
- Eksport transkrypcji do **TXT** oraz napisów **SRT** z czasami segmentów.
- Pliki wynikowe importu są odseparowane od nagrań na żywo: `last_import.txt` / `last_import.srt` nie nadpisują `last_capture.*`.
- Całość pracuje na telefonie bez internetu, bez zgody MediaProjection dla plików lokalnych.
- Dostępne kodeki zależą od dekoderów Androida na konkretnym urządzeniu; pliki z DRM nie są obsługiwane.
- Wybierz model Whisper przed rozpoczęciem transkrypcji pliku. Język transkrypcji: polski.

## Ograniczenia Androida

AudioPlaybackCapture nie potrafi przechwycić każdego dźwięku systemowego. Aplikacja źródłowa musi zezwalać na capture; treści DRM, rozmowy/VoIP i aplikacje, które jawnie blokują playback capture, mogą dawać ciszę. Android pokazuje systemową zgodę MediaProjection przed każdym nowym nagraniem.

## Build Windows

Uruchom PowerShell:

```powershell
.\build_windows.ps1
```

Wymagane: JDK 17+, Android SDK 36 i NDK 25.2.9519653. Skrypt może doinstalować brakujące SDK/NDK, jeśli `sdkmanager` jest dostępny.

Wyniki:

- `out/WhisperLive-v1.2.0-arm64-debug.apk`
- `out/WhisperLive-v1.2.0-arm64-release.apk`
