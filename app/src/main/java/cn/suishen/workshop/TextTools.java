package cn.suishen.workshop;
import java.text.Normalizer;
import java.util.*;
import java.util.regex.*;
public final class TextTools {
    private TextTools() {}
    private static final Pattern WORD=Pattern.compile("[a-z0-9]+|[\\p{IsHan}]+");
    private static final Pattern SENTENCE=Pattern.compile("[^。！？!?\\n]+[。！？!?]?|[^\\n]+$");
    private static final String[] COCO=("person:人 演员 人物 行人|bicycle:自行车 单车|car:汽车 轿车|motorcycle:摩托车|airplane:飞机|bus:公交车|train:火车|truck:卡车|boat:船|traffic light:红绿灯|fire hydrant:消防栓|stop sign:停车标志|parking meter:停车计费器|bench:长椅|bird:鸟|cat:猫|dog:狗|horse:马|sheep:羊|cow:牛|elephant:大象|bear:熊|zebra:斑马|giraffe:长颈鹿|backpack:背包|umbrella:伞|handbag:手提包|tie:领带|suitcase:行李箱|frisbee:飞盘|skis:滑雪板|snowboard:滑雪板|sports ball:球|kite:风筝|baseball bat:球棒|baseball glove:棒球手套|skateboard:滑板|surfboard:冲浪板|tennis racket:网球拍|bottle:瓶子 水瓶|wine glass:酒杯|cup:杯子 水杯 咖啡杯|fork:叉子|knife:餐刀|spoon:勺子|bowl:碗|banana:香蕉|apple:苹果|sandwich:三明治|orange:橙子|broccoli:西兰花|carrot:胡萝卜|hot dog:热狗|pizza:披萨|donut:甜甜圈|cake:蛋糕|chair:椅子 座椅|couch:沙发|potted plant:盆栽 植物|bed:床|dining table:桌子 桌面 餐桌|toilet:马桶|tv:电视|laptop:电脑 笔记本|mouse:鼠标|remote:遥控器|keyboard:键盘|cell phone:手机 电话|microwave:微波炉|oven:烤箱|toaster:烤面包机|sink:水槽|refrigerator:冰箱|book:书 书本|clock:钟表|vase:花瓶|scissors:剪刀|teddy bear:玩具熊|hair drier:吹风机|toothbrush:牙刷").split("\\|");
    public static String objectLabel(String english){
        String key=english.trim().toLowerCase(Locale.ROOT);
        for(String pair:COCO) if(pair.startsWith(key+":"))return pair.substring(pair.indexOf(':')+1)+" "+key;
        return english;
    }
    private static Map<String,Integer> tokens(String source){
        String normalized=Normalizer.normalize(source,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        Map<String,Integer> result=new HashMap<>();
        Matcher words=WORD.matcher(normalized);
        while(words.find()){
            String part=words.group();
            if(Character.UnicodeScript.of(part.codePointAt(0))==Character.UnicodeScript.HAN){
                int[] cp=part.codePoints().toArray();
                for(int i=0;i<cp.length;i++){
                    if(cp.length==1)result.merge(new String(cp,i,1),1,Integer::sum);
                    if(i+1<cp.length)result.merge(new String(cp,i,2),1,Integer::sum);
                }
            }else result.merge(part,1,Integer::sum);
        }
        return result;
    }
    public static List<Integer> rank(String query,List<String> documents){
        Map<String,Integer> q=tokens(query);
        if(q.isEmpty()||documents.isEmpty())return Collections.emptyList();
        List<Map<String,Integer>> docTokens=new ArrayList<>();
        Map<String,Integer> df=new HashMap<>();
        int total=0;
        for(String doc:documents){
            Map<String,Integer> terms=tokens(doc);docTokens.add(terms);total+=terms.values().stream().mapToInt(Integer::intValue).sum();
            for(String term:q.keySet())if(terms.containsKey(term))df.merge(term,1,Integer::sum);
        }
        double average=Math.max(1,(double)total/documents.size());
        final double[] score=new double[documents.size()];List<Integer> selected=new ArrayList<>();
        for(int i=0;i<score.length;i++){
            Map<String,Integer> terms=docTokens.get(i);int size=terms.values().stream().mapToInt(Integer::intValue).sum();
            for(String key:q.keySet()){
                int tf=terms.getOrDefault(key,0);if(tf==0)continue;
                double idf=Math.log1p((documents.size()-df.get(key)+0.5)/(df.get(key)+0.5));
                score[i]+=idf*tf*2.2/(tf+1.2*(.25+.75*size/average));
            }
            if(score[i]>0)selected.add(i);
        }
        selected.sort((a,b)->Double.compare(score[b],score[a]));
        return selected;
    }
    public static String summarize(String source,int limit){
        List<String> s=new ArrayList<>();Matcher m=SENTENCE.matcher(source);
        while(m.find())if(!m.group().trim().isEmpty())s.add(m.group().trim());
        if(limit<=0||s.isEmpty())return "";
        if(s.size()<=limit)return String.join("\n",s);
        List<Map<String,Integer>> terms=new ArrayList<>();Map<String,Integer> df=new HashMap<>();
        for(String line:s){Map<String,Integer> words=tokens(line);terms.add(words);for(String w:words.keySet())df.merge(w,1,Integer::sum);}
        List<Integer> order=new ArrayList<>();double[] weights=new double[s.size()];
        for(int i=0;i<s.size();i++){
            weights[i]=(i==0?.9:0)+terms.get(i).keySet().stream().mapToDouble(w->Math.log(df.get(w)+1.0)).sum()/Math.sqrt(Math.max(1,terms.get(i).size()));
            if(s.get(i).matches(".*(完成|截止|负责|决定|需要|计划|目标|提交).*"))weights[i]+=1.25;
            order.add(i);
        }
        order.sort((a,b)->Double.compare(weights[b],weights[a]));
        List<Integer> chosen=new ArrayList<>(order.subList(0,limit));Collections.sort(chosen);
        List<String> result=new ArrayList<>();for(int i:chosen)result.add(s.get(i));return String.join("\n",result);
    }
    public static String proofread(String text){
        return text.replace("己经","已经").replace("己就位","已就位").replace("因该","应该").replace("以经","已经")
            .replace("素才","素材").replace("帐户","账户").replaceAll("([，。；！？])\\1+","$1").replaceAll("[ \\t]+([，。！？；])","$1");
    }
    public static String ticket(String text){
        String[] names={"报修","权限申请","使用咨询"};
        String[][] groups={{"异响","故障","无法开机","损坏","维修","漏水","报错","死机","报修","坏了"},{"权限","授权","开通","帐号","账号","访问被拒","登录"},{"怎么","如何","请问","咨询","帮助","步骤","说明"}};
        int best=0,winner=-1,second=0;
        for(int i=0;i<names.length;i++){int score=0;for(String k:groups[i])if(text.contains(k))score++;
            if(score>best){second=best;best=score;winner=i;}else if(score>second)second=score;}
        return best>0&&best>second?names[winner]:"待人工分流";
    }
}
