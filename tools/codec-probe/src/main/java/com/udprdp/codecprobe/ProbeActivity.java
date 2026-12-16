package com.udprdp.codecprobe;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Bundle;
import android.view.*;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.zip.*;

public final class ProbeActivity extends Activity {
    private static final int EXPORT=1, IMPORT=2, CAPTURE=3, EXPORT_SOURCE=4;
    private File sourceExport;
    private Button source,sourceSave,frameControl,vbv;
    private boolean vbvSelected;
    private TextView sourceStatus;
    private boolean sourceStarting,tv;
    private FrameLayout content;
    private LinearLayout menu;
    private final com.udprdp.common.AmbientBackground ambient=new com.udprdp.common.AmbientBackground();
    private android.opengl.GLSurfaceView game;
    private TextView gameHud;
    private int previousOrientation;
    private Button[] controls;
    private Button preferredFocus;
    private final android.os.Handler sourceUi=new android.os.Handler(android.os.Looper.getMainLooper());
    private final Runnable refreshSource=new Runnable(){public void run(){if(!destroyed){if(SourceProbeService.running)sourceStarting=false;else if(!sourceStarting&&game!=null)finishGame();buttons();if(gameHud!=null){updateGameHud();}sourceUi.postDelayed(this,500);}}};
    private static final long SAMPLE_LIMIT=24L*1024*1024, TOTAL_LIMIT=100L*1024*1024;
    private Button local,load,save;
    private TextView report;
    private ScrollView scroll;
    private SurfaceView video;
    private volatile Thread worker;
    private File samples,incoming;
    private boolean destroyed;
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        tv=getSystemService(android.app.UiModeManager.class).getCurrentModeType()==android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
            ||getPackageManager().hasSystemFeature("android.software.leanback");
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        samples=new File(getCacheDir(),"local-samples");
        incoming=new File(getCacheDir(),"incoming-samples");
        if(!samples.isDirectory())samples.mkdirs();
        if(!incoming.isDirectory())incoming.mkdirs();
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int p=(int)(12*getResources().getDisplayMetrics().density);
        root.setPadding(p,p,p,p);
        TextView heading=new TextView(this);
        heading.setText("UDP-RDP Diagnostics • Локальные тесты");heading.setTextSize(20);heading.setTextColor(android.graphics.Color.WHITE);
        root.addView(heading);
        local=new Button(this);local.setText("1. Проверить кодеки устройства");root.addView(local);
        load=new Button(this);load.setText("2. Проверить архив со смартфона");root.addView(load);
        save=new Button(this);save.setText("3. Сохранить отчёт и образцы ZIP");root.addView(save);
        source=new Button(this);source.setText("4. Qualcomm EXTREME — 60 Гц");root.addView(source);
        sourceSave=new Button(this);sourceSave.setText("5. Сохранить последний TXT-отчёт");root.addView(sourceSave);
        frameControl=new Button(this);frameControl.setText("6. Возможности управления кадром");root.addView(frameControl);
        frameControl.setOnClickListener(v->start(()->{
            StringBuilder result=new StringBuilder();
            CodecProbe.frameControlCapabilities(line->{result.append(line).append('\n');append(line);});
            File dir=new File(getFilesDir(),"source-reports");
            if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Cannot create report directory");
            File f=new File(dir,"frame-control-"+System.currentTimeMillis()+".txt");
            try(FileOutputStream out=new FileOutputStream(f)){out.write(result.toString().getBytes(StandardCharsets.UTF_8));}
            append("Готово: нажмите 5 для сохранения "+f.getName());
        }));
        vbv=new Button(this);vbv.setText("7. P_MIN24 · 6 профилей · 24 мин");root.addView(vbv);
        vbv.setOnClickListener(v->chooseVbv());
        sourceStatus=new TextView(this);root.addView(sourceStatus);
        source.setOnClickListener(v->chooseSource());sourceSave.setOnClickListener(v->chooseSourceReport());
        video=new SurfaceView(this);
        root.addView(video,new LinearLayout.LayoutParams(-1,0,1f));
        scroll=new ScrollView(this);
        report=new TextView(this);report.setTextIsSelectable(true);
        scroll.addView(report);root.addView(scroll,new LinearLayout.LayoutParams(-1,0,2f));
        controls=new Button[]{local,load,save,source,sourceSave,frameControl,vbv};
        for(Button b:controls)com.udprdp.common.Ui.INSTANCE.styleButton(this,b,b==source,false);
        root.setBackground(ambient);
        if(tv){
            root.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
            video.setFocusable(false);video.setFocusableInTouchMode(false);
            report.setTextIsSelectable(false);report.setFocusable(false);report.setFocusableInTouchMode(false);
            scroll.setFocusable(false);scroll.setFocusableInTouchMode(false);
            scroll.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            for(Button b:controls){
                b.setId(View.generateViewId());b.setFocusable(true);b.setFocusableInTouchMode(true);
                b.setOnFocusChangeListener((v,focused)->{if(focused)preferredFocus=b;});
            }
        }
        menu=root;content=new FrameLayout(this);content.addView(menu,new FrameLayout.LayoutParams(-1,-1));setContentView(content);
        local.setOnClickListener(v->{
            Surface s=video.getHolder().getSurface();
            if(s==null||!s.isValid()){append("Surface not ready");return;}
            start(()->CodecProbe.runLocal(samples,s,this::append));
        });
        load.setOnClickListener(v->{
            Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE);
            pick(i,IMPORT);
        });
        save.setOnClickListener(v->{
            Intent i=new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE)
                .putExtra(Intent.EXTRA_TITLE,"UDP-RDP-W01.1-"+android.os.Build.MODEL.replaceAll("[^a-zA-Z0-9._-]","_")+"-"+System.currentTimeMillis()+".zip");
            pick(i,EXPORT);
        });
        video.getHolder().addCallback(new SurfaceHolder.Callback() {
            @Override public void surfaceCreated(SurfaceHolder h){buttons();}
            @Override public void surfaceChanged(SurfaceHolder h,int format,int width,int height){buttons();}
            @Override public void surfaceDestroyed(SurfaceHolder h){Thread w=worker;if(w!=null)w.interrupt();buttons();}
        });
        append("Тестовая программа не изменяет настройки UDP-RDP. Кнопки 1–3: синтетический тест кодеков. Кнопки 4–5: захват экрана без ТВ и экспорт статистики.");
        buttons();
        if(state==null&&!tv&&getIntent().getBooleanExtra("burst",false))chooseVbv();
    }
    private void pick(Intent i,int code) {
        try{startActivityForResult(i,code);}
        catch(android.content.ActivityNotFoundException e){append("Документ-провайдер отсутствует. Отчёт доступен на экране и через logcat (CodecProbe).");}
    }
    private void append(String text) {
        android.util.Log.i("CodecProbe",text);
        runOnUiThread(()->{
            if(destroyed)return;
            report.append(text+"\n");
            scroll.post(()->scroll.scrollTo(0,Math.max(0,report.getHeight()-scroll.getHeight())));
        });
    }
    private void buttons() {
        boolean idle=worker==null&&!destroyed&&!SourceProbeService.running&&!sourceStarting;
        Surface s=video.getHolder().getSurface();
        boolean ready=s!=null&&s.isValid();
        local.setEnabled(idle&&ready);load.setEnabled(idle&&ready);save.setEnabled(idle);
        source.setText(SourceProbeService.running?"4. Остановить тест задержки":"4. Qualcomm EXTREME — 60 Гц");
        source.setEnabled(!destroyed&&worker==null&&!sourceStarting);sourceSave.setEnabled(idle);frameControl.setEnabled(idle);vbv.setEnabled(idle&&!tv);
        sourceStatus.setText(SourceProbeService.status);
        if(tv)updateRemoteFocus();
    }
    private void updateRemoteFocus(){
        if(controls==null)return;
        Button first=null,previous=null;
        for(Button b:controls){
            if(!b.isEnabled())continue;
            if(first==null)first=b;
            b.setNextFocusUpId(previous==null?b.getId():previous.getId());
            b.setNextFocusDownId(b.getId());
            if(previous!=null)previous.setNextFocusDownId(b.getId());
            previous=b;
        }
        if(hasWindowFocus()&&first!=null){
            View current=getCurrentFocus();
            boolean valid=false;
            for(Button b:controls)if(current==b&&b.isEnabled())valid=true;
            if(!valid)(preferredFocus!=null&&preferredFocus.isEnabled()?preferredFocus:first).requestFocus();
        }
    }
    @Override public void onWindowFocusChanged(boolean focused){
        super.onWindowFocusChanged(focused);
        if(focused&&tv&&!destroyed)updateRemoteFocus();
    }
    private void requestSourceConsent(){
        android.media.projection.MediaProjectionManager manager=getSystemService(android.media.projection.MediaProjectionManager.class);
        Intent consent=android.os.Build.VERSION.SDK_INT>=34?manager.createScreenCaptureIntent(android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay()):manager.createScreenCaptureIntent();
        try{startActivityForResult(consent,CAPTURE);}catch(Exception e){append("MediaProjection unavailable: "+e);}
    }
    @Override protected void onResume(){super.onResume();ambient.setAnimating(game==null);sourceUi.removeCallbacks(refreshSource);sourceUi.post(refreshSource);}
    @Override protected void onPause(){sourceUi.removeCallbacks(refreshSource);if(game!=null){stopGame();game.onPause();}ambient.setAnimating(false);super.onPause();}
    private void openGame(){
        previousOrientation=getRequestedOrientation();
        SourceGameClock.reset();
        ambient.setAnimating(false);
        if(vbvSelected){
            BurstGameView burst=new BurstGameView(this);
            burst.setVbvTransitions(true);
            game=burst;
        }else game=new GameStressView(this);
        menu.setVisibility(View.GONE);
        content.addView(game,new FrameLayout.LayoutParams(-1,-1));
        gameHud=new TextView(this);gameHud.setTextColor(0xffe6f5ea);gameHud.setTextSize(12);
        gameHud.setTypeface(android.graphics.Typeface.MONOSPACE);gameHud.setBackgroundColor(0xb5101715);
        int pad=(int)(8*getResources().getDisplayMetrics().density);gameHud.setPadding(pad,pad,pad,pad);
        FrameLayout.LayoutParams hudParams=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.START);hudParams.setMargins(pad,pad,pad,pad);
        content.addView(gameHud,hudParams);updateGameHud();
        setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }
    private void updateGameHud(){
        if(vbvSelected){
            // Avoid changing captured HUD every second during static phases.
            String text="P_MIN24 · 6 ПРОФИЛЕЙ\n"+(SourceProbeService.running?SourceProbeService.status:"Подготовка");
            if(!android.text.TextUtils.equals(gameHud.getText(),text))gameHud.setText(text);
            return;
        }
        long seconds=(SourceGameClock.remainingMs(android.os.SystemClock.elapsedRealtime())+999)/1000;
        String text=String.format(Locale.ROOT,"%s  %02d:%02d\n%s\n%s","QUALCOMM EXTREME",seconds/60,seconds%60,SourceProbeService.running?SourceProbeService.status:"Подготовка",SourceProbeService.running?SourceProbeService.hud:"Ожидание захвата");
        if(!android.text.TextUtils.equals(gameHud.getText(),text))gameHud.setText(text);
    }
    private void finishGame(){
        closeGame();
        String name=SourceProbeService.burstReport;
        if(!vbvSelected||name==null||isFinishing())return;
        File file=new File(getFilesDir(),"source-reports/"+name);
        if(!file.isFile())return;
        new android.app.AlertDialog.Builder(this)
            .setTitle(SourceProbeService.status.startsWith("COMPLETE")?"Тест завершён":"Тест остановлен")
            .setMessage(SourceProbeService.status+"\n\nСохраните отчёт "+name+".")
            .setPositiveButton("Сохранить TXT",(dialog,which)->exportReport(file))
            .setNegativeButton("Позже",null).show();
    }
    private void closeGame(){
        if(game==null)return;
        if(gameHud!=null){content.removeView(gameHud);gameHud=null;}
        content.removeView(game);game=null;menu.setVisibility(View.VISIBLE);ambient.setAnimating(true);
        getWindow().getDecorView().setSystemUiVisibility(0);setRequestedOrientation(previousOrientation);
    }
    private void stopGame(){
        if(SourceProbeService.running||sourceStarting)startService(new Intent(this,SourceProbeService.class).setAction(SourceProbeService.STOP));
    }
    @Override public void onBackPressed(){if(game!=null){stopGame();return;}super.onBackPressed();}
    private void chooseVbv(){
        if(worker!=null||sourceStarting||SourceProbeService.running)return;
        new android.app.AlertDialog.Builder(this).setTitle("P_MIN24 · 6 профилей · 24 мин")
            .setMessage("Установите 60 Гц и остановите трансляцию UDP-RDP. Разрешите захват всего экрана. Держите смартфон горизонтально и не сворачивайте приложение.\n\nСравним CBR и P_MIN24 на 720p/1080p/1440p при 30 и 60 FPS. 24 этапа по минуте, два прогона каждого режима. Неподдерживаемые этапы отмечаются в отчёте. При перегреве или заряде ≤15% тест остановится.\n\nПосле теста сохраните TXT кнопкой 5. Изображения не сохраняются.")
            .setPositiveButton("Начать",(d,which)->{vbvSelected=true;requestSourceConsent();}).setNegativeButton("Отмена",null).show();
    }
    private void chooseSource(){
        if(worker!=null||sourceStarting)return;
        if(SourceProbeService.running){startService(new Intent(this,SourceProbeService.class).setAction(SourceProbeService.STOP));return;}
        new android.app.AlertDialog.Builder(this).setTitle("Qualcomm EXTREME — 60 Гц")
            .setMessage("Вручную установите 60 Гц в настройках смартфона. Остановите UDP-RDP. Непрерывный тест: "+SourceProbeProfile.AUTO_COUNT+" этапов, без охлаждающих пауз. При отклонении герцовки, перегреве или низком заряде тест остановится. Следующий запуск продолжит незавершённый этап. Без зарядки, не сворачивайте приложение.")
            .setPositiveButton("Начать",(d,which)->{vbvSelected=false;requestSourceConsent();})
            .setNegativeButton("Отмена",null).show();
    }
    private void chooseSourceReport(){
        File latest=EncoderSweepPlan.latestReport(new File(getFilesDir(),"source-reports"));
        if(latest==null){append("Нет TXT-отчётов");return;}
        exportReport(latest);
    }
    private void exportReport(File latest){
        sourceExport=latest;
        pick(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,latest.getName()),EXPORT_SOURCE);
    }
    interface Task {void run() throws Exception;}
    private void start(Task task) {
        if(worker!=null)return;
        worker=new Thread(()->{
            try{task.run();}
            catch(InterruptedException e){append("CANCELLED");Thread.currentThread().interrupt();}
            catch(Exception e){append("PROBE FAILED: "+e);}
            finally{runOnUiThread(()->{worker=null;if(!destroyed)buttons();});}
        },"codec-probe");
        buttons();worker.start();
    }
    @Override protected void onActivityResult(int request,int result,Intent data) {
        super.onActivityResult(request,result,data);
        if(result!=RESULT_OK||data==null||worker!=null||SourceProbeService.running)return;
        if(request==CAPTURE){
            Intent i=new Intent(this,SourceProbeService.class).putExtra("permission",data).putExtra("vbvTest",vbvSelected);
            if(vbvSelected)SourceProbeService.burstReport=null;
            try{sourceStarting=true;openGame();buttons();startForegroundService(i);
                sourceUi.postDelayed(()->{sourceStarting=false;if(!destroyed)buttons();},3000);
                append(vbvSelected?"P_MIN24 · 6 профилей. Для экспорта нажмите 5.":"EXTREME: "+SourceProbeProfile.AUTO_COUNT+" этапов, физические 60 Гц.");
            }catch(Exception e){sourceStarting=false;closeGame();buttons();append("Не удалось запустить тест: "+e);}return;
        }
        if(data.getData()==null)return;Uri uri=data.getData();
        if(request==EXPORT_SOURCE){
            File f=sourceExport;
            if(f!=null)start(()->{
                try(InputStream in=new FileInputStream(f);OutputStream out=getContentResolver().openOutputStream(uri,"w")){
                    if(out==null)throw new IOException("Cannot open destination");copy(in,out,16L*1024*1024);
                }append("TXT-отчёт сохранён");
            });return;
        }
        if(request==EXPORT){
            String snapshot=report.getText().toString();
            start(()->exportZip(uri,snapshot));
        }else if(request==IMPORT){
            Surface s=video.getHolder().getSurface();
            start(()->importZip(uri,s));
        }
    }
    private void exportZip(Uri uri,String snapshot) throws Exception {
        try(OutputStream raw=getContentResolver().openOutputStream(uri,"w")){
            if(raw==null)throw new IOException("Cannot open destination");
            try(ZipOutputStream zip=new ZipOutputStream(raw)){
                zip.putNextEntry(new ZipEntry("report.txt"));
                zip.write(snapshot.getBytes(StandardCharsets.UTF_8));zip.closeEntry();
                for(String mime:CodecProbe.MIMES)for(String mode:CodecProbe.MODES){
                    CodecProbe.notCancelled();
                    File f=new File(samples,CodecProbe.name(mime,mode));
                    if(!f.isFile())continue;
                    zip.putNextEntry(new ZipEntry(f.getName()));
                    try(InputStream in=new FileInputStream(f)){copy(in,zip,SAMPLE_LIMIT);}
                    zip.closeEntry();
                }
            }
        }
        append("ZIP saved");
    }
    private void importZip(Uri uri,Surface surface) throws Exception {
        // Accept only the named codec/mode samples and report.txt; no arbitrary paths.
        java.util.Set<String> seen=new java.util.HashSet<>();
        long total=0;
        try(InputStream raw=getContentResolver().openInputStream(uri)){
            if(raw==null)throw new IOException("Cannot open archive");
            try(ZipInputStream zip=new ZipInputStream(raw)){
                for(ZipEntry entry;(entry=zip.getNextEntry())!=null;){
                    CodecProbe.notCancelled();
                    String name=entry.getName();
                    if(entry.isDirectory()||(!name.equals("report.txt")&&!CodecProbe.sampleName(name))||!seen.add(name))throw new IOException("Unexpected ZIP entry "+name);
                    long limit=Math.min(TOTAL_LIMIT-total,name.equals("report.txt")?256L*1024:SAMPLE_LIMIT);
                    if(name.equals("report.txt"))total+=copy(zip,new OutputStream(){@Override public void write(int b){} @Override public void write(byte[] b,int off,int len){}},limit);
                    else {
                        File f=new File(incoming,name);
                        try(OutputStream out=new FileOutputStream(f)){total+=copy(zip,out,limit);}
                        catch(Exception e){f.delete();throw e;}
                    }
                    zip.closeEntry();
                }
            }
        }
        int count=0;
        for(String mime:CodecProbe.MIMES)for(String mode:CodecProbe.MODES){
            String name=CodecProbe.name(mime,mode);
            if(!seen.contains(name))continue;
            CodecProbe.notCancelled();
            File f=new File(incoming,name);
            append("PHONE SAMPLE "+name+" sha256="+hash(f));
            try{CodecProbe.decode(f,null,surface,this::append);
                if(mode.equals("ltr")||mode.equals("baseline"))CodecProbe.decodeGap(f,null,surface,this::append); }
            catch(InterruptedException e){throw e;}
            catch(Exception e){append("DECODE "+name+" FAILED: "+e);}
            count++;
        }
        append("Imported samples tested="+count+"; check each COMPLETE/FAILED/UNSUPPORTED result.");
    }
    private static long copy(InputStream in,OutputStream out,long max) throws Exception {
        byte[] buffer=new byte[32768];long count=0;
        for(int n;(n=in.read(buffer))!=-1;){
            CodecProbe.notCancelled();
            if(n>max-count)throw new IOException("Archive size limit");
            out.write(buffer,0,n);count+=n;
        }
        return count;
    }
    private static String hash(File f) throws Exception {
        MessageDigest md=MessageDigest.getInstance("SHA-256");
        try(InputStream in=new FileInputStream(f)){
            byte[] b=new byte[32768];for(int n;(n=in.read(b))!=-1;){CodecProbe.notCancelled();md.update(b,0,n);}
        }
        StringBuilder text=new StringBuilder();for(byte b:md.digest())text.append(String.format(Locale.ROOT,"%02x",b&255));return text.toString();
    }
    @Override protected void onDestroy(){
        destroyed=true;if(game!=null){stopGame();closeGame();}sourceUi.removeCallbacksAndMessages(null);Thread w=worker;if(w!=null)w.interrupt();super.onDestroy();
    }
}
