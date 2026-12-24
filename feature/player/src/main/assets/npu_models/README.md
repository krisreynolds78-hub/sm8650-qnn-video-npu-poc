# Compiled Hexagon HTP Context Binaries

Place compiled `.bin` context binaries for your target Snapdragon SoC here (they are git-ignored to keep the repository lightweight):

- `nomosuni_otf_compact_2x_360p_w8a8_v75.bin`
- `nomosuni_otf_compact_2x_540p_w8a8_v75.bin`
- `ani4kv2_ultracompact_2x_360p_w8a8_v75.bin`
- `ani4kv2_ultracompact_2x_540p_w8a8_v75.bin`
- `ani4kv2_ultracompact_2x_720p_w8a8_v75.bin`
- `rife49_arbt_128x256_w8a8_v75.bin`
- `rife49_arbt_192x320_w8a8_v75.bin`
- `rife49_arbt_192x320_w8a16_v75.bin`

Generate them reproducibly from open-source checkpoints using:

```bash
python npu-tools/build_npu_models.py --qnn-sdk "$QNN_SDK_ROOT" --soc sm8650 --rife49-pth /path/to/rife49.pth
```
