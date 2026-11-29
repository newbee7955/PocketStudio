# 动作验证录像

四段无声短片取自 Taco Fleur（Cavemantraining）于 2017 年 11 月 15 日发布的原创录像 *Jumping jacks and burpees*。原作和此处四段改编录像均使用 CC BY-SA 4.0。改动包括截取、去声、裁黑边、缩小、抽帧和 H.264 重新编码，第三段另加遮挡。[作者发布页](https://commons.wikimedia.org/wiki/File:Jumping_jacks_and_burpees.webm) · [原始 WebM](https://upload.wikimedia.org/wikipedia/commons/5/57/Jumping_jacks_and_burpees.webm) · [许可证](https://creativecommons.org/licenses/by-sa/4.0/)

原始文件为 6,544,177 字节，SHA-256 为 `1c8370a29c52b5b1538f03f8c63be6cdc9333dea3cbd77cc8f2af0dbe496d5b4`。Wikimedia 公布的 SHA-1 为 `de0408ee2f90afba376f23d86f48d6c98d4eb42b`。FFmpeg 7.1 解得 1,356 个视频帧。第零帧在原片的呈现时间（PTS）为 3 ms。下表原片和短片的结束时间均指最后一个保留帧的 PTS。

| 测试文件 | 原片起止 ms | 短片末帧 ms | 帧数 | SHA-256 |
| --- | ---: | ---: | ---: | --- |
| clip01.mp4 | 10213–13416 | 3203 | 49 | `acfaef8ded8549c8a500fc1431ce86d62d15bfc35ac170cbb580fb5a0722a7ea` |
| clip02.mp4 | 26029–31234 | 5205 | 79 | `bceba31abcc4b842c40d6c5827dc50171ab2eb686c1f5636301aacdd96520abf` |
| clip03.mp4 | 26029–31234 | 5205 | 79 | `5ab1cf6c6346975d1b02eca150eb535ffd170f8947ea3d5666d650baecbf972c` |
| clip04.mp4 | 33970–42445 | 8475 | 89 | `699b28dab3b08da2f88754bca42f8c52268755fdebc3d48e80f52bd1536baed5` |

## 人工对照

盲验时只给模型短片画面、实际采样时间及动作要求。以下为看片后标注的对照。表中的提示可以分别单独运行。

| 文件 | 双臂由身侧举过头顶再放下 | 双手撑地，双腿向后蹬直，收腿回到站姿 |
| --- | --- | --- |
| clip01.mp4 | 已完成。正面可见双脚随举臂跳开，在放下手臂时并拢。 | 未见此步。人保持直立，全程手离地。 |
| clip02.mp4 | 未见此步。手由身侧下落撑地、回到身侧。 | 已完成。侧面可见两次完整循环。 |
| clip03.mp4 | 待核对。遮挡覆盖演员。 | 待核对。与 clip02 同时间段、同帧，肢体和支撑面接触不可见。 |
| clip04.mp4 | 已完成。先反复向上举臂，侧面可见身体跳动。 | 已完成。其后两次撑地、伸腿和收脚回站。 |

下列均为短片毫秒时间，可在画面中核对。

- clip01 第一次举臂时，334 ms 双手在身侧，1068 ms 过头，1402 ms 放下。之后的举臂可在 1802 ms 和 2603 ms 看到。
- clip02 第一次支撑时，467 ms 俯身，1268 ms 肩部在双掌上方且腿向后伸直，1668 ms 收脚，2402 ms 已站直。第二次的支撑和站回分别可在 3871 ms、4938 ms 看到。
- clip04 的 0、601、2136 ms 分别可见手臂在身侧、举过头、再次放下。3537 ms 可见俯身，4371 ms 伸直成平板，4872 ms 收腿，5706 ms 已站直。第二次平板可见于 7074 ms，8475 ms 已站直。可以用“先举臂再撑地”和逆序动作清单检验顺序。前段使用侧面机位，脚向左右张开的幅度在画面上难以量出。

## 复现

原片中的帧按解码呈现顺序从零编号。四段均在时间线上连续，每个输出时间等于该原帧 PTS 减去第一个保留帧的 PTS。第四段的实际相邻间隔包括 66、67、100、101、166 和 167 ms。

| 文件 | FFmpeg `select` 表达式 |
| --- | --- |
| clip01.mp4 | `between(n,306,402)*not(mod(n-306,2))` |
| clip02.mp4、clip03.mp4 | `between(n,780,936)*not(mod(n-780,2))` |
| clip04.mp4 | `between(n,1018,1113)*not(mod(n-1018,2))+between(n,1114,1208)*not(mod(n-1114,5))+between(n,1209,1274)*not(mod(n-1209,3))` |

将下列命令中的 EXPR 换成表中的表达式，将 OUT.mp4 换成相应文件名。制作 clip03 时，在裁切和缩放之间插入 `drawbox=x=150:y=0:w=320:h=ih:color=0x60656b:t=fill`。保留了原片约 33 ms 的末帧显示时间。

```shell
ffmpeg -i movement-original.webm -map 0:v:0 -an -sn -dn -vf "select='EXPR',setpts=PTS-STARTPTS,crop=640:360:0:60,scale=480:270:flags=lanczos" -fps_mode vfr -enc_time_base 1/1000 -video_track_timescale 1000 -c:v libx264 -pix_fmt yuv420p -crf 21 -preset medium -threads 1 -bf 0 -g 24 -bsf:v setts=duration=33 -map_metadata -1 -movflags +faststart OUT.mp4
```
