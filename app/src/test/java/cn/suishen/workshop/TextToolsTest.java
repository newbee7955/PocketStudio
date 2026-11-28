package cn.suishen.workshop;

import static org.junit.Assert.*;
import org.junit.Test;
import java.util.*;

public class TextToolsTest {
    @Test public void ChineseQueriesRankRelevantParagraphAndExcludeNoMatches() {
        List<String> passages = Arrays.asList("开启相机前，请先确认演员全身入镜。", "退回样品需要登记冷链温度并核对交接单。", "文档序号");
        assertEquals(Arrays.asList(1), TextTools.rank("样品冷链交接", passages));
        assertTrue(TextTools.rank("月球轨道", passages).isEmpty());
    }
    @Test public void extractiveSummaryPreservesSourceAndOrder(){
        String a="会议确认本周拍摄。剧组讨论了镜头安排。周五前完成拍摄并提交原片。下周一复盘。";
        String sum=TextTools.summarize(a,2);
        String[] parts=sum.split("\n");
        assertEquals(2,parts.length);assertTrue(a.indexOf(parts[0])<a.indexOf(parts[1]));
    }
    @Test public void correctionsAreExplicitAndKeepNames(){
        assertEquals("镜头已就位，资料已归档。",TextTools.proofread("镜头己就位，，资料已归档。"));
    }
    @Test public void classificationCanAbstain(){
        assertEquals("权限申请",TextTools.ticket("新同事无法登录，请开通帐号访问权限"));
        assertEquals("报修",TextTools.ticket("设备无法开机，电机有异响"));
        assertEquals("待人工分流",TextTools.ticket("周末见"));
    }
    @Test public void multilingualObjectNamesCanBeRetrieved(){
        assertFalse(TextTools.rank("桌上的水杯",Arrays.asList(TextTools.objectLabel("cup"))).isEmpty());
    }
}
