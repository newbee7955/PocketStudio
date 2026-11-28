package cn.suishen.workshop.vision

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.PointF
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import cn.suishen.workshop.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlin.math.*

private fun Mark.json()=JSONObject().put("x",x).put("y",y).put("w",w).put("h",h).put("name",name).put("active",active).put("spec",spec).put("quantity",quantity)
private fun parseMarks(a:JSONArray?)=List(a?.length()?:0){i->val o=a!!.getJSONObject(i);Mark(o.getDouble("x").toFloat(),o.getDouble("y").toFloat(),o.getDouble("w").toFloat(),o.getDouble("h").toFloat(),o.getString("name"),o.getBoolean("active"),o.optString("spec"),o.optInt("quantity",1).coerceIn(1,99999))}
private fun parseBrushes(a:JSONArray?)=List(a?.length()?:0){i->val o=a!!.getJSONArray(i);Brush(o.getDouble(0).toFloat(),o.getDouble(1).toFloat(),o.getDouble(2).toFloat(),o.getBoolean(3),o.optInt(4,i))}
@Composable fun StillScreen(id:String,store:StudioStore,existing:Work?,upstream:Work?,onSaved:(Work)->Unit){
    val ctx=store.context;val job=rememberJobUi();val draftKey="image/"+(existing?.id?:upstream?.let{id+"/"+it.id}?:id)
    val old=remember(id,existing?.id){runCatching{JSONObject(store.draft(draftKey)?:existing?.data?:"{}")}.getOrElse{JSONObject()}}
    var path by rememberSaveable(id){mutableStateOf(old.optString("source").ifBlank{if(upstream?.mime?.startsWith("image/")==true)upstream.outputPath?:upstream.mediaPath.orEmpty() else upstream?.mediaPath.orEmpty()})}
    var name by rememberSaveable(id){mutableStateOf(old.optString("title").ifBlank{existing?.title?:toolById.getValue(id).name})}
    var back by rememberSaveable(id){mutableStateOf(old.optString("background","蓝底"))}
    var sizeName by rememberSaveable(id){mutableStateOf(old.optString("size","一寸"))}
    var editMode by rememberSaveable(id){mutableStateOf("选择主体")}
    var radius by rememberSaveable(id){mutableFloatStateOf(.035f)}
    var pointX by rememberSaveable(id){mutableFloatStateOf(old.optDouble("x",-1.0).toFloat())}
    var pointY by rememberSaveable(id){mutableFloatStateOf(old.optDouble("y",-1.0).toFloat())}
    var marks by remember(id){mutableStateOf(parseMarks(old.optJSONArray("marks")))}
    var detectedMarks by remember(id){mutableStateOf(parseMarks(old.optJSONArray("detections")))}
    var selectedMark by rememberSaveable(id){mutableIntStateOf(-1)}
    var comparing by remember{mutableStateOf(false)}
    var brushes by remember(id){mutableStateOf(parseBrushes(old.optJSONArray("brushes")))}
    var counted by remember(id){mutableStateOf(old.optBoolean("counted",false))}
    var undo by remember(id){mutableStateOf<List<Mark>?>(null)}
    var b by remember(id){mutableStateOf<Bitmap?>(null)}
    var mask by remember(id){mutableStateOf<Bitmap?>(null)}
    var face by remember(id){mutableStateOf<PointF?>(null)}
    var output by remember(id){mutableStateOf<Bitmap?>(null)}
    var original by rememberSaveable{mutableStateOf(false)}
    var pending by rememberSaveable{mutableStateOf("")}
    val background=when(back){"白底"->android.graphics.Color.WHITE;"红底"->0xffbc3b40.toInt();else->0xff468bba.toInt()}
    fun collect()=JSONObject().put("source",path).put("title",name).put("background",back).put("size",sizeName).put("x",pointX).put("y",pointY)
        .put("marks",JSONArray().apply{marks.forEach{put(it.json())}}).put("detections",JSONArray().apply{detectedMarks.forEach{put(it.json())}}).put("counted",counted)
        .put("brushes",JSONArray().apply{brushes.forEach{put(JSONArray().put(it.x).put(it.y).put(it.radius).put(it.keep).put(it.stroke))}})
    LaunchedEffect(path,name,back,sizeName,pointX,pointY,marks,brushes,counted){if(path.isNotBlank())store.setDraft(draftKey,collect().toString())}
    fun change(file:File){path=file.path;b=null;mask=null;output=null;marks=emptyList();detectedMarks=emptyList();selectedMark=-1;brushes=emptyList();pointX=-1f;pointY=-1f;counted=false;undo=null;original=false;job.clear()}
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->if(uri!=null)job.run{change(store.importFile(uri,"image"))}}
    val camera=rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()){ok->if(pending.isNotBlank()){val f=File(pending);if(ok&&f.length()>0)change(f)else f.delete();pending=""}}
    fun shoot(){runCatching{val f=store.newFile("jpg");pending=f.path;camera.launch(FileProvider.getUriForFile(ctx,ctx.packageName+".files",f))}.onFailure{job.report("摄像头不可用，可从相册选择图片")}}
    val permit=rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()){if(it)shoot()else job.report("未授权相机，可选择本机图片")}
    LaunchedEffect(path){b=null;mask=null;output=null;face=null;if(path.isNotBlank())try{b=withContext(Dispatchers.IO){ImageEngine.read(File(path))}}catch(e:Exception){job.report("图片读取失败，请重新选择")}}
    LaunchedEffect(b,pointX,pointY){val source=b?:return@LaunchedEffect;if(id=="sticker"&&pointX>=0)try{
        mask=null;output=null;mask=ImageEngine.mask(ctx,source,PointF(pointX,pointY))
    }catch(c:kotlinx.coroutines.CancellationException){throw c}catch(e:Exception){job.report(e.message?:"选区生成失败")}}
    LaunchedEffect(b,mask,brushes,back,sizeName,face,pointX,pointY){val source=b?:return@LaunchedEffect;val m=mask?:return@LaunchedEffect
        output=withContext(Dispatchers.Default){val cut=ImageEngine.cut(source,m,brushes);if(id=="idphoto")ImageEngine.portrait(cut,if(pointX>=0)PointF(pointX,pointY)else face,sizeName=="二寸",background).also{cut.recycle()}else cut}
    }
    ScreenColumn {
        PageHeading(toolById.getValue(id).name,when(id){"count"->"拍清物件后进行检测，点框排除误检，点空白处补标。";"sticker"->"点一下要保留的主体，再用保留或擦除修整边缘。";else->"选择正面照片，提取人像并按证件照规格裁切。"})
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedButton({pick.launch(arrayOf("image/*"))},enabled=!job.busy){Text("选图片")}
            OutlinedButton({if(ContextCompat.checkSelfPermission(ctx,Manifest.permission.CAMERA)==PackageManager.PERMISSION_GRANTED)shoot()else permit.launch(Manifest.permission.CAMERA)},enabled=!job.busy){Text("拍摄")}
            TextButton({job.run{val asset=if(id=="idphoto")"astronaut.png" else "coffee.png";change(store.sample("demo/"+asset,asset.substringAfterLast('.')))}},enabled=!job.busy){Text("用示例")}
        }
        b?.let{source->
            val shown=if(original||comparing||output==null||id=="count")source else output!!
            val displayRatio=shown.width.toFloat()/shown.height
            Box(Modifier.fillMaxWidth().aspectRatio(displayRatio).clip(RoundedCornerShape(14.dp)).background(MaterialTheme.colorScheme.surfaceContainer).pointerInput(id,source,editMode,radius){
                if(id=="sticker"&&editMode!="选择主体"){
                    val pathPoints=mutableListOf<Brush>()
                    fun add(p:Offset){val x=(p.x/size.width).coerceIn(0f,1f);val y=(p.y/size.height).coerceIn(0f,1f)
                        val last=pathPoints.lastOrNull();val dx=x-(last?.x?:x);val dy=y-(last?.y?:y)
                        val count=if(last==null)1 else ceil(hypot(dx,dy)/radius.coerceAtLeast(.005f)*2).toInt().coerceIn(1,100)
                        repeat(count){i->val t=(i+1f)/count;pathPoints+=Brush(x-dx*(1-t),y-dy*(1-t),radius,editMode=="保留",(brushes.lastOrNull()?.stroke?:0)+1)}
                    }
                    detectDragGestures(onDragStart={pathPoints.clear();add(it)},onDragEnd={if(mask!=null){brushes=brushes+pathPoints;original=false};pathPoints.clear()},onDragCancel={pathPoints.clear()}){c,_->c.consume();add(c.position)}
                }
            }.pointerInput(id,source,editMode,radius){
                detectTapGestures(onLongPress={if(id=="sticker")comparing=true},onPress={try{tryAwaitRelease()}finally{comparing=false}}) {tap->
                    val x=(tap.x/size.width).coerceIn(0f,1f);val y=(tap.y/size.height).coerceIn(0f,1f)
                    when(id){
                        "count"->{undo=marks;val i=marks.indices.filter{abs(marks[it].x-x)<=max(.035f,marks[it].w/2)&&abs(marks[it].y-y)<=max(.035f,marks[it].h/2)}.minByOrNull{abs(marks[it].x-x)+abs(marks[it].y-y)}
                            selectedMark=i?:marks.size;marks=if(i==null)marks+Mark(x,y,.08f,.08f,"手工补标")else marks.mapIndexed{j,v->if(i==j)v.copy(active=!v.active)else v};counted=true}
                        "sticker"->if(editMode=="选择主体"){brushes=emptyList();pointX=x;pointY=y;original=false}else if(mask!=null){brushes=brushes+Brush(x,y,radius,editMode=="保留",(brushes.lastOrNull()?.stroke?:0)+1);original=false}
                        "idphoto"->if(original||output==null){pointX=x;pointY=y;original=false}
                    }
                }
            }){
                Image(shown.asImageBitmap(),"图片预览",Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds)
                if(id=="count")Canvas(Modifier.matchParentSize()){for(m in marks){val pos=Offset((m.x-m.w/2)*size.width,(m.y-m.h/2)*size.height);drawRect(if(m.active)Color(0xff43d999)else Color(0xffe56865),pos,Size(m.w*size.width,m.h*size.height),style=Stroke(3.dp.toPx()))}}
            }
            when(id){
                "idphoto"->{Chips(listOf("一寸","二寸"),sizeName){sizeName=it};Chips(listOf("蓝底","白底","红底"),back){back=it}
                    Primary("提取人像",!job.busy){job.run{val center=ImageEngine.faceCenter(ctx,source);face=center;mask=ImageEngine.mask(ctx,source,null);original=false;if(center==null)job.report("未定位到清晰人脸，可查看原图并点选脸部中心")}}}
                "count"->{Primary("检测物件",!job.busy){job.run{val detected=ImageEngine.detect(ctx,source);undo=marks;detectedMarks=detected;marks=detected;selectedMark=if(marks.isEmpty())-1 else 0;counted=true;if(detected.isEmpty())job.report("未检测到物件，可在图上点选补标")}}
                    if(counted){Text("已确认 "+marks.filter{it.active}.sumOf{it.quantity}+" 件",style=MaterialTheme.typography.titleLarge)
                        if(marks.isNotEmpty())Chips(marks.indices.map{(it+1).toString()},(selectedMark+1).toString()){selectedMark=it.toInt()-1}
                        marks.getOrNull(selectedMark)?.let{m->
                            fun replace(value:Mark){undo=marks;marks=marks.toMutableList().also{it[selectedMark]=value}}
                            FormField("类别",m.name,{replace(m.copy(name=it))})
                            FormField("规格",m.spec,{replace(m.copy(spec=it))})
                            var quantity by remember(selectedMark,m.quantity){mutableStateOf(m.quantity.toString())}
                            FormField("数量",quantity,{s->quantity=s;s.toIntOrNull()?.takeIf{it in 1..99999}?.let{replace(m.copy(quantity=it))}})
                            TextButton({replace(m.copy(active=!m.active))}){Text(if(m.active)"排除这一项" else "恢复这一项")}
                        };if(undo!=null)TextButton({marks=undo.orEmpty();undo=null}){Text("撤销上次更改")}}}
                "sticker"->{Chips(listOf("选择主体","保留","擦除"),editMode){editMode=it};if(editMode!="选择主体"){Text("笔刷大小");Slider(radius,{radius=it},valueRange=.01f.. .12f);if(brushes.isNotEmpty())TextButton({val k=brushes.last().stroke;brushes=brushes.dropLastWhile{it.stroke==k}}){Text("撤销一笔")}}}
            }
            if(output!=null)TextButton({original=!original}){Text(if(original)"查看结果" else "查看原图")}
            FormField("作品名称",name,{name=it})
            Primary("保存到资料库",!job.busy&&name.isNotBlank()&&((id=="count"&&counted)||output!=null)){
                job.run{
                    val ext=when(id){"count"->"csv";"idphoto"->"jpg";else->"png"};val out=store.newFile(ext);val count=marks.filter{it.active}.sumOf{it.quantity}
                    withContext(Dispatchers.IO){if(id=="count")out.writeText("\uFEFF编号,类别,规格,数量,中心X,中心Y,框宽,框高\n"+marks.filter{it.active}.mapIndexed{i,m->listOf(i+1,m.name,m.spec,m.quantity,m.x,m.y,m.w,m.h).joinToString(","){v->"\""+v.toString().replace("\"","\"\"")+"\""}}.joinToString("\n"))
                        else out.outputStream().use{check(output!!.compress(if(id=="idphoto")Bitmap.CompressFormat.JPEG else Bitmap.CompressFormat.PNG,95,it))}}
                    val work=(existing?:Work(tool=id,title=name)).copy(title=name,summary=when(id){"count"->"$count 件";"idphoto"->"$sizeName · $back";else->"透明 PNG"},mediaPath=path,outputPath=out.path,mime=when(id){"count"->"text/csv";"idphoto"->"image/jpeg";else->"image/png"},data=collect().toString())
                    val saved=store.save(work);store.setDraft(draftKey,null);onSaved(saved)
                }
            }
        }
        JobNotice(job)
    }
}
