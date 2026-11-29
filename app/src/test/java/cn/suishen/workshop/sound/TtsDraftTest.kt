package cn.suishen.workshop.sound

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class TtsDraftTest {
    private val legacy = "vits-icefall-zh-aishell3 · 5511d651b784 · sherpa-onnx 2.0.3"

    @Test fun newAndUnrenderedLegacyDraftsUseTheAuditionedKokoroFemaleVoice() {
        val former = JSONObject().put("modelVersion", legacy).put("voice", "173").put("text", "开始排练").toString()
        for (saved in listOf(null, former)) {
            val draft = SoundDraft.restore("tts", saved, null, null)
            assertEquals("3", draft.voice)
            assertTrue(JSONObject(draft.json("tts")).getString("modelVersion").startsWith("kokoro-int8-multi-lang-v1_1"))
        }
        assertEquals("开始排练", SoundDraft.restore("tts", former, null, null).text)
    }

    @Test fun anExistingLegacyWaveKeepsItsOriginalModelAndVoiceWhenSavedAgain() {
        for (specified in listOf(true, false)) {
            val stored = JSONObject().put("audioPath", "/media/voice.wav")
                .put("sampleRate", 8000).put("voice", "173").put("text", "保持这条录音")
            if (specified) stored.put("modelVersion", legacy)
            val restored = SoundDraft.restore("tts", stored.toString(), null, null)
            val saved = JSONObject(restored.json("tts"))
            assertEquals(legacy, saved.getString("modelVersion"))
            assertEquals("173", saved.getString("voice"))
            assertEquals(8000, saved.getInt("sampleRate"))
            assertEquals("/media/voice.wav", saved.getString("audioPath"))
        }
    }

    @Test fun newlySelectedMaleVoiceSurvivesSavingAndReopeningADraft() {
        val fresh = SoundDraft.restore("tts", null, null, null).copy(voice = "58")
        val result = SoundDraft.restore("tts", fresh.json("tts"), null, null)
        assertEquals("58", result.voice)
        assertTrue(JSONObject(result.json("tts")).getString("modelVersion").startsWith("kokoro-int8-multi-lang-v1_1"))
    }

    @Test fun regeneratingLegacyAudioStartsWithKokoroAndKeepsTheOriginalDraftPlayable() {
        val stored = JSONObject().put("audioPath", "/media/old.wav").put("sampleRate", 8000)
            .put("modelVersion", legacy).put("voice", "173").put("speed", "0.8").put("text", "回头看我")
        val original = SoundDraft.restore("tts", stored.toString(), null, null)
        val next = original.forSynthesis()
        assertEquals("3", next.voice)
        assertEquals("0.8", next.speed)
        assertEquals("回头看我", next.text)
        assertEquals("Kokoro · 女声 01", next.recordedVoiceLabel)
        assertEquals("", next.path)
        assertEquals(0, next.rate)
        assertEquals("AISHELL-3 · 音色 173", original.recordedVoiceLabel)
        assertEquals("/media/old.wav", original.path)
    }
}
