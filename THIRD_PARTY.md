# 运行库、模型和示例素材

应用使用的各个模型文件名、下载地址、原始发布方、字节数和 SHA-256 均保存在 `app/src/main/assets/model-lock.json`。运行时会逐文件校验，许可证正文位于 `app/src/main/assets/licenses`。

| 组件 | 在项目中的用途与来源 |
| --- | --- |
| AndroidX、Kotlin、MediaPipe Tasks | 原生界面、相机、视频、存储及人体、手部、表情和图像识别，采用 Apache-2.0。[MediaPipe](https://github.com/google-ai-edge/mediapipe) |
| Google LiteRT、YAMNet | 环境声分类，模型输入和输出标签来自固定版本的模型文件。[LiteRT](https://github.com/google-ai-edge/LiteRT) · [YAMNet](https://github.com/tensorflow/models/tree/master/research/audioset/yamnet) |
| sherpa-onnx 2.0.3 | 流式 Zipformer 中英转写、VITS 普通话合成与共用的原生 ONNX Runtime。发布物和词典模型的来源保存在模型清单与 speech-sources.json。[sherpa-onnx](https://github.com/k2-fsa/sherpa-onnx) |
| ONNX Runtime | 中文图文检索与参照图检索。Java/JNI 源自官方 Android 1.28.0，JNI 的三个符号版本声明适配语音 AAR 内的 1.28.2 原生库，两端共用同一份运行时。适配器可用 app/libs/build_ort_jni_only.py 重建，目录中包含 MIT 和第三方通知。[ONNX Runtime](https://github.com/microsoft/onnxruntime) |
| CLIP ViT-B/32、多语言 DistilBERT 与投影层 | 量化的图像与文本编码器输出 512 维检索向量。具体来源及处理方式见 assets/licenses/CLIP-sources.md。[图像编码器](https://huggingface.co/Xenova/clip-vit-base-patch32) · [多语言文本编码器](https://huggingface.co/sentence-transformers/clip-ViT-B-32-multilingual-v1) |
| Qwen2.5-0.5B-Instruct | 可选中文指令模型，Apache-2.0。按需下载固定修订的 .task 文件。[Android 转换包](https://huggingface.co/litert-community/Qwen2.5-0.5B-Instruct) |
| PDFBox-Android | 读取 PDF 的文字层，Apache-2.0。[PDFBox-Android](https://github.com/TomRoush/PdfBox-Android) |

三个演示图片沿用 scikit-image 示例集。astronaut 取自 NASA 的 Eileen Collins 肖像，coffee 由 Rachel Michetti 拍摄并以 CC0 提供，rocket 是 SpaceX 发布的 DSCOVR 发射照片。桌边动作动画及时间标注沿用本项目交互原型，固定普通话示例用于播放和识别。用户输入的台词由离线语音模型另行合成。[scikit-image 数据集与逐图说明](https://scikit-image.org/docs/stable/api/skimage.data.html)
