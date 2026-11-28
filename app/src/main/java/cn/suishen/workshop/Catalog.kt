package cn.suishen.workshop

data class Tool(val id: String, val name: String, val group: String, val use: String)

val catalog =
    listOf(
        Tool("rehearsal", "AI 动作排练", "动作", "按要求拍摄，逐步回看"),
        Tool("idphoto", "证件照换底", "影像", "人像抠图与尺寸裁切"),
        Tool("count", "拍照盘点", "影像", "检测物件并人工补标"),
        Tool("sticker", "点选贴纸", "影像", "点选物体，导出透明贴纸"),
        Tool("prompt", "手势提词", "动作", "张掌滚动，握拳暂停"),
        Tool("squat", "健身计数", "动作", "记录深蹲与起身次数"),
        Tool("face", "表情动捕", "动作", "保存面部表情系数"),
        Tool("draw", "隔空画板", "动作", "捏合落笔，松开提笔"),
        Tool("env", "环境声提醒", "声音", "识别环境声并记录事件"),
        Tool("tts", "台词试音", "声音", "合成普通话语音"),
        Tool("asr", "录音转字幕", "声音", "转写音频，校对时间轴"),
        Tool("media", "素材搜索", "资料", "从描述或参考图找画面"),
        Tool("manual", "资料查询", "资料", "检索文档中的原文"),
        Tool("notes", "笔记整理", "资料", "提取要点与校对文字"),
        Tool("ticket", "工单分流", "资料", "判断类别，核对后提交"),
    )
val toolById = catalog.associateBy(Tool::id)
val toolGroups = listOf("全部", "影像", "动作", "声音", "资料")
