@echo off
rem VoiceRead PC companion (Windows): opens the control page in its own window, and starts the
rem companion in the background if it is not already running. Settings are on that page.
start "" /min "%~dp0voiceread-companion.exe" --open
