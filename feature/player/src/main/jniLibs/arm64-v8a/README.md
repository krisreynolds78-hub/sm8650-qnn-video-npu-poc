# Qualcomm QNN HTP Android Runtime Libraries (arm64-v8a)

Proprietary Qualcomm AI Runtime (QAIRT / QNN) `.so` libraries are intentionally excluded from Git.
Run the setup script to copy them from your local QAIRT SDK installation:

```powershell
# Windows (PowerShell)
.\npu-tools\setup_qnn_sdk.ps1 -SdkRoot "C:\path\to\qairt\2.49.0" -HtpArch v75
```

```bash
# Linux / macOS
./npu-tools/setup_qnn_sdk.sh /path/to/qairt/2.49.0 v75
```
