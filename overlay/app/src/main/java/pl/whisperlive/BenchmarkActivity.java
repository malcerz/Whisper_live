package pl.whisperlive;

import android.app.Activity;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.WindowManager;
import android.widget.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class BenchmarkActivity extends Activity {
    private static final String[] MODES={"cpu","cpuopt","snapcpu","vulkan","opencl","mtk","hexagon"};
    private static final Class<?>[] SERVICES={BenchWorkerService.Cpu.class,BenchWorkerService.Cpuopt.class,BenchWorkerService.Snapcpu.class,BenchWorkerService.Vulkan.class,BenchWorkerService.Opencl.class,BenchWorkerService.Mtk.class,BenchWorkerService.Hexagon.class};
    private static final String PREFS="benchmark_settings";
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final AtomicBoolean cancelled=new AtomicBoolean();
    private final StringBuilder report=new StringBuilder();
    private final CheckBox[] enabled=new CheckBox[MODES.length];
    private Uri model,audio,npu;
    private TextView result,chosen,status;
    private Button start,stop,share,save,pickModel,pickAudio,pickNpu;
    private Spinner threads,duration,cooldown;
    private GithubUpdater updater;
    private boolean running,preparing,destroyed;
    private CheckBox clSafe,vkCpuDecoder;
    private Spinner vkProfile,hexProfile;
    private CheckBox hexVerbose;
    private Button saveNative;
    private String cpuReference=null,cpuReferenceMode=null;
    private int unverified;
    private static final double MAX_WORD_DIVERGENCE=0.35;
    private long workerStartedAt;
    private File work,reportFile;
    private int index=-1,workerPid,nt,sampleCount,cooldownMs,passed,failed,skipped;
    private boolean[] selected;
    private ServiceConnection connection;
    private Runnable timeout,nextTask,diagPoll;
    private String progress="";
    private int generation;

    @Override public void onCreate(Bundle b){
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        reportFile=new File(getFilesDir(),"last_benchmark.txt");
        LinearLayout l=new LinearLayout(this);l.setOrientation(1);l.setPadding(24,24,24,24);ScrollView sc=new ScrollView(this);sc.addView(l);setContentView(sc);
        TextView title=new TextView(this);title.setTextSize(24);title.setText("Whisper Benchmark");l.addView(title);
        Button update=button(l,"Sprawdź aktualizację",()->updater.check(true));updater=new GithubUpdater(this,update,()->running);
        TextView version=new TextView(this);version.setText("Wersja "+updater.installedVersion());l.addView(version);
        chosen=new TextView(this);l.addView(chosen);
        pickModel=button(l,"Wybierz model GGML .bin",()->pick(1));
        pickAudio=button(l,"Wybierz plik audio",()->pick(2));
        pickNpu=button(l,"Opcjonalnie: Whisper Tiny MT6878 .tflite",()->pick(3));
        threads=spinner(l,"Wątki CPU",new String[]{"1","2","4","6","8"},3);
        duration=spinner(l,"Długość próbki audio [s]",new String[]{"30","60","120","180"},2);
        cooldown=spinner(l,"Przerwa między testami [s]",new String[]{"0","15","30","60"},1);
        for(int i=0;i<MODES.length;i++){CheckBox box=new CheckBox(this);box.setText(MODES[i]+(i==5?" — tylko enkoder NPU":i==6?" — Qualcomm NPU HTP (SM8845/SM8850, eksperymentalny)":""));box.setChecked(i!=6||isHexagonTarget());l.addView(box);enabled[i]=box;}
        vkProfile=spinner(l,"Profil Vulkan",new String[]{"STANDARD (FP16, optymalizacje)","SAFE FP16 (pozostałe ograniczenia)","SAFE FP32 (jak 0.2.5)"},0);
        hexProfile=spinner(l,"Profil Qualcomm Hexagon",new String[]{"AUTO","HMX preferowany","HVX bez HMX","FLASH ATTENTION (eksperymentalny)","ENCODER HTP + DECODER CPU"},0);
        hexVerbose=new CheckBox(this);hexVerbose.setText("Hexagon: pełny log tensorów (diagnostyka)");l.addView(hexVerbose);
        clSafe=new CheckBox(this);clSafe.setText("OpenCL: profil zgodności SAFE");clSafe.setChecked(false);l.addView(clSafe);
        vkCpuDecoder=new CheckBox(this);vkCpuDecoder.setText("Vulkan hybrydowy: enkoder GPU, dekoder CPU");vkCpuDecoder.setChecked(!isMtk());l.addView(vkCpuDecoder);
        start=button(l,"START — testuj wybrane backendy",this::start);
        stop=button(l,"STOP",this::stop);
        share=button(l,"Udostępnij wspólny raport",()->startActivity(Intent.createChooser(new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,report.toString()),"Raport")));
        save=button(l,"Zapisz wspólny log TXT",()->startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("text/plain").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"WhisperBenchmark-"+Build.MODEL+".txt"),4));
        saveNative=button(l,"Zapisz logi natywne ZIP",()->startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).setType("application/zip").addCategory(Intent.CATEGORY_OPENABLE).putExtra(Intent.EXTRA_TITLE,"WhisperNative-"+Build.MODEL+".zip"),5));
        status=new TextView(this);status.setTextSize(16);l.addView(status);
        result=new TextView(this);result.setTextSize(14);result.setTextIsSelectable(true);l.addView(result);
        restore();
        try{if(reportFile.isFile()){try(InputStream in=new FileInputStream(reportFile)){ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[8192];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);report.append(new String(out.toByteArray(),StandardCharsets.UTF_8));}}}catch(IOException ignored){}
        refresh();updater.check(false);
    }
    private Button button(LinearLayout l,String t,Runnable r){Button b=new Button(this);b.setText(t);b.setAllCaps(false);b.setOnClickListener(v->r.run());l.addView(b);return b;}
    private Spinner spinner(LinearLayout l,String label,String[] items,int selected){TextView t=new TextView(this);t.setText(label);l.addView(t);Spinner s=new Spinner(this);s.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,items));s.setSelection(selected);l.addView(s);return s;}
    private void pick(int id){startActivityForResult(new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION|Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION),id);}
    @Override protected void onActivityResult(int id,int code,Intent data){
        super.onActivityResult(id,code,data);if(updater.onActivityResult(id))return;
        if(code!=RESULT_OK||data==null||data.getData()==null)return;Uri uri=data.getData();
        if(id==5){
            try(OutputStream raw=getContentResolver().openOutputStream(uri)){
                if(raw==null)throw new IOException("Brak pliku");
                try(java.util.zip.ZipOutputStream zip=new java.util.zip.ZipOutputStream(raw)){
                    File[] logs=new File(getFilesDir(),"last-native").listFiles();
                    if(logs!=null)for(File f:logs)if(f.isFile()){
                        zip.putNextEntry(new java.util.zip.ZipEntry(f.getName()));
                        try(InputStream in=new FileInputStream(f)){byte[] buf=new byte[65536];int n;while((n=in.read(buf))!=-1)zip.write(buf,0,n);}
                        zip.closeEntry();
                    }
                }
            }catch(Exception e){toast(e.toString());}
            return;
        }
        if(id==4){try(OutputStream out=getContentResolver().openOutputStream(uri)){if(out==null)throw new IOException("Brak pliku");out.write(report.toString().getBytes(StandardCharsets.UTF_8));}catch(Exception e){toast(e.toString());}return;}
        if(id<1||id>3)return;
        try{getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION);}catch(SecurityException ignored){}
        if(id==1)model=uri;if(id==2)audio=uri;if(id==3)npu=uri;persist();refresh();
    }
    private void toast(String t){Toast.makeText(this,t,Toast.LENGTH_LONG).show();}
    private Uri restored(SharedPreferences p,String key){String s=p.getString(key,"");if(s.isEmpty())return null;Uri u=Uri.parse(s);for(UriPermission g:getContentResolver().getPersistedUriPermissions())if(g.isReadPermission()&&u.equals(g.getUri()))return u;return null;}
    private void restore(){SharedPreferences p=getSharedPreferences(PREFS,MODE_PRIVATE);model=restored(p,"model");audio=restored(p,"audio");npu=restored(p,"npu");threads.setSelection(Math.max(0,Math.min(4,p.getInt("threads",3))));duration.setSelection(Math.max(0,Math.min(3,p.getInt("duration",2))));cooldown.setSelection(Math.max(0,Math.min(3,p.getInt("cooldown",1))));vkProfile.setSelection(Math.max(0,Math.min(2,p.getInt("vkProfile",0))));hexProfile.setSelection(Math.max(0,Math.min(4,p.getInt("hexProfile",0))));hexVerbose.setChecked(p.getBoolean("hexVerbose",false));clSafe.setChecked(p.getBoolean("clSafe",false));vkCpuDecoder.setChecked(p.getBoolean("vkCpuDecoder",!isMtk()));for(int i=0;i<MODES.length;i++)enabled[i].setChecked(p.getBoolean(MODES[i],i!=6||isHexagonTarget()));}
    private void persist(){SharedPreferences.Editor e=getSharedPreferences(PREFS,MODE_PRIVATE).edit().putString("model",model==null?"":model.toString()).putString("audio",audio==null?"":audio.toString()).putString("npu",npu==null?"":npu.toString()).putInt("threads",threads.getSelectedItemPosition()).putInt("duration",duration.getSelectedItemPosition()).putInt("cooldown",cooldown.getSelectedItemPosition()).putInt("vkProfile",vkProfile.getSelectedItemPosition()).putInt("hexProfile",hexProfile.getSelectedItemPosition()).putBoolean("hexVerbose",hexVerbose.isChecked()).putBoolean("clSafe",clSafe.isChecked()).putBoolean("vkCpuDecoder",vkCpuDecoder.isChecked());for(int i=0;i<MODES.length;i++)e.putBoolean(MODES[i],enabled[i].isChecked());e.apply();}
    @Override protected void onPause(){persist();super.onPause();}
    private String name(Uri u){return u==null?"—":u.getLastPathSegment();}
    private void refresh(){chosen.setText("GGML: "+name(model)+"\nAudio: "+name(audio)+"\nNPU MediaTek (model opcjonalny): "+name(npu));start.setEnabled(!running&&model!=null&&audio!=null);stop.setEnabled(running);pickModel.setEnabled(!running);pickAudio.setEnabled(!running);pickNpu.setEnabled(!running);threads.setEnabled(!running);duration.setEnabled(!running);cooldown.setEnabled(!running);vkProfile.setEnabled(!running);hexProfile.setEnabled(!running);hexVerbose.setEnabled(!running);File[] nativeLogs=new File(getFilesDir(),"last-native").listFiles();saveNative.setEnabled(!running&&nativeLogs!=null&&nativeLogs.length>0);clSafe.setEnabled(!running);vkCpuDecoder.setEnabled(!running);for(CheckBox b:enabled)b.setEnabled(!running);share.setEnabled(!running&&report.length()>0);save.setEnabled(!running&&report.length()>0);status.setText(progress);result.setText(report);}
    private void log(String t){report.append(t);result.setText(report);try(FileOutputStream out=new FileOutputStream(reportFile)){out.write(report.toString().getBytes(StandardCharsets.UTF_8));out.getFD().sync();}catch(IOException e){toast("Błąd zapisu logu: "+e);}}
    private void copy(Uri uri,File f)throws IOException{try(InputStream in=getContentResolver().openInputStream(uri);OutputStream out=new FileOutputStream(f)){if(in==null)throw new IOException("Brak pliku");byte[] b=new byte[1024*1024];int n;while((n=in.read(b))!=-1){if(cancelled.get())throw new IOException("Anulowano");out.write(b,0,n);}}}
    private int value(Spinner s){return Integer.parseInt(s.getSelectedItem().toString());}
    private void start(){
        if(running)return;if(updater.isRunning()){toast("Trwa sprawdzanie lub pobieranie aktualizacji.");return;}
        persist();selected=new boolean[MODES.length];boolean any=false;for(int i=0;i<MODES.length;i++){selected[i]=enabled[i].isChecked();any|=selected[i];}if(!any){toast("Wybierz backend");return;}
        running=true;preparing=true;cancelled.set(false);index=-1;passed=failed=skipped=unverified=0;cpuReference=null;cpuReferenceMode=null;report.setLength(0);nt=value(threads);int sec=value(duration);cooldownMs=1000*value(cooldown);
        progress="Przygotowanie wspólnej próbki audio i modelu";refresh();
        log("Whisper Benchmark "+updater.installedVersion()+"\n"+Build.MANUFACTURER+" "+Build.MODEL+" / Android "+Build.VERSION.RELEASE+" / "+soc()+"\nModel: "+name(model)+"\nAudio: "+name(audio)+"\nNPU MediaTek (model opcjonalny): "+name(npu)+"\nWątki: "+nt+" | Limit: "+sec+" s | Przerwa: "+cooldownMs/1000+" s\nData: "+new Date()+"\n");
        if(selected[3]||selected[4]||selected[6]) {
            boolean hasCpu=false;for(int i=0;i<3;i++)if(selected[i]&&skipReason(i)==null)hasCpu=true;
            if(!hasCpu){int ref=cpuFeature("i8mm")&&cpuFeature("asimddp")?2:cpuFeature("asimddp")?1:0;for(int i=ref;i>=0;i--){selected[i]=true;if(skipReason(i)==null){log("Automatyczna referencja CPU: "+MODES[i]+"\n");break;}selected[i]=false;}}
            log("Walidacja GPU/NPU: porównanie słów z referencją CPU; próg rozbieżności 35%. To nie jest pomiar WER względem ręcznej transkrypcji.\n");
        }
        log("Vulkan: "+vkProfile.getSelectedItem()+" | hybryda: "+vkCpuDecoder.isChecked()+" | OpenCL: "+(clSafe.isChecked()?"SAFE":"STANDARD")+"\n");
        log("Hexagon: "+hexProfile.getSelectedItem()+" | kandydat HTP: "+(isHexagonTarget()?soc():"nie") +" | verbose: "+hexVerbose.isChecked()+"\n");
        work=new File(getCacheDir(),"suite-"+SystemClock.elapsedRealtime());
        new Thread(()->{
            try{
                if(!work.mkdirs())throw new IOException("Brak katalogu testu");
                copy(model,new File(work,"model.bin"));if(npu!=null&&selected[5]&&isMtk())copy(npu,new File(work,"npu.tflite"));
                final int[] count={0};int max=sec*16000;
                try(DataOutputStream out=new DataOutputStream(new BufferedOutputStream(new FileOutputStream(new File(work,"audio.f32"))))){
                    try{ImportedAudioDecoder.stream(this,audio,cancelled,(a,n,d)->{if(cancelled.get())throw new InterruptedException();int k=Math.min(n,max-count[0]);for(int i=0;i<k;i++)out.writeFloat(a[i]);count[0]+=k;if(count[0]==max)throw new SampleComplete();});}catch(SampleComplete done){}
                }
                if(count[0]<16000||cancelled.get())throw new IOException("Brak wystarczającej próbki lub anulowano");
                handler.post(()->{if(destroyed){deleteWork();return;}preparing=false;sampleCount=count[0];log(String.format(Locale.ROOT,"PCM wspólne: %.2f s / mono 16 kHz\n",sampleCount/16000.));if(cancelled.get())finishSuite();else next();});
            }catch(Throwable e){handler.post(()->{preparing=false;if(destroyed){deleteWork();return;}log("\nBŁĄD przygotowania: "+e+"\n");failed++;finishSuite();});}
        },"prepare-suite").start();
    }
    private static String soc(){return Build.VERSION.SDK_INT>=31?Build.SOC_MODEL:Build.HARDWARE;}
    private boolean isHexagonTarget(){String s=soc().toUpperCase(Locale.ROOT);return s.contains("SM8845")||s.contains("SM8850");}
    private boolean isMtk(){String s=(soc()+" "+Build.HARDWARE+" "+Build.MODEL+" "+Build.MANUFACTURER).toLowerCase(Locale.ROOT);return s.contains("mt6878")||s.contains("dimensity")||s.contains("mediatek")||s.contains("g86");}
    private boolean cpuFeature(String flag){try(BufferedReader r=new BufferedReader(new FileReader("/proc/cpuinfo"))){String line;while((line=r.readLine())!=null)if(line.toLowerCase(Locale.ROOT).startsWith("features")&&Arrays.asList(line.trim().split("\\s+")).contains(flag))return true;}catch(IOException ignored){}return false;}
    private String skipReason(int i){
        if(!selected[i])return "wyłączony przez użytkownika";
        if(i==1&&!cpuFeature("asimddp"))return "brak potwierdzonego ARM DotProd";
        if(i==2&&(!cpuFeature("i8mm")||!cpuFeature("asimddp")))return "brak potwierdzonego I8MM/DotProd";
        if(i==6&&!isHexagonTarget())return "HTP w tej wersji przeznaczony dla SM8845/SM8850 (v79/v81)";
        if(i==5&&(!isMtk()||npu==null))return !isMtk()?"model NPU MT6878 tylko dla MediaTek":"nie wybrano modelu MT6878";
        File lib=new File(getApplicationInfo().nativeLibraryDir,"libwhisper_"+(i==5?"cpu":MODES[i])+".so");if(!lib.isFile())return "backend nie został skompilowany do tego APK";
        return null;
    }
    private void next(){
        if(!running||destroyed)return;if(cancelled.get()){finishSuite();return;}
        while(++index<MODES.length){
            String reason=skipReason(index);if(reason!=null){skipped++;log("\n=== "+MODES[index]+" | POMINIĘTY: "+reason+" ===\n");continue;}
            break;
        }
        if(index>=MODES.length){finishSuite();return;}
        final int token=++generation;workerPid=0;workerStartedAt=System.currentTimeMillis();progress="Test "+(index+1)+"/"+MODES.length+": "+MODES[index];status.setText(progress);log("\n=== "+MODES[index]+" | START ===\n");
        Messenger response=new Messenger(new Handler(Looper.getMainLooper(),msg->{
            if(token!=generation||!running)return true;
            Bundle b=msg.getData();if(msg.what==BenchWorkerService.HELLO){workerPid=b.getInt("pid");}
            else if(msg.what==BenchWorkerService.PROGRESS){status.setText(progress+" — "+b.getString("text",""));}
            else if(msg.what==BenchWorkerService.DONE){workerPid=b.getInt("pid",workerPid);complete(b.getBoolean("success"),b.getString("text",""));}
            return true;
        }));
        connection=new ServiceConnection(){
            @Override public void onServiceConnected(ComponentName name,IBinder binder){if(token!=generation||!running)return;try{
                Message msg=Message.obtain(null,BenchWorkerService.RUN);msg.replyTo=response;Bundle b=new Bundle();b.putInt("threads",nt);b.putInt("samples",sampleCount);b.putString("model",new File(work,"model.bin").getAbsolutePath());b.putString("pcm",new File(work,"audio.f32").getAbsolutePath());b.putString("npu",new File(work,"npu.tflite").getAbsolutePath());b.putString("diag",new File(work,MODES[index]+".native.log").getAbsolutePath());b.putBoolean("gpuSafe",index==3?vkProfile.getSelectedItemPosition()!=0:index==4&&clSafe.isChecked());b.putBoolean("vkFp32",index==3&&vkProfile.getSelectedItemPosition()==2);b.putBoolean("vkCpuDecoder",vkCpuDecoder.isChecked());b.putInt("hexProfile",hexProfile.getSelectedItemPosition());b.putBoolean("hexVerbose",hexVerbose.isChecked());msg.setData(b);new Messenger(binder).send(msg);
            }catch(Exception e){complete(false,"IPC: "+e);}}
            @Override public void onServiceDisconnected(ComponentName name){if(token==generation&&running)complete(false,"Proces backendu zakończył się niespodziewanie (np. native crash).");}
            @Override public void onBindingDied(ComponentName name){if(token==generation&&running)complete(false,"Proces backendu utracił połączenie.");}
            @Override public void onNullBinding(ComponentName name){if(token==generation&&running)complete(false,"Backend nie udostępnił interfejsu.");}
        };
        try{if(!bindService(new Intent(this,SERVICES[index]),connection,Context.BIND_AUTO_CREATE)){complete(false,"Nie można uruchomić procesu");return;}}catch(Exception e){complete(false,e.toString());return;}
        timeout=()->{if(token==generation&&running)complete(false,"Timeout backendu (15 min).");};handler.postDelayed(timeout,15*60_000L);
        if(index==3||index==4||index==6){diagPoll=new Runnable(){public void run(){if(token!=generation||!running)return;File f=new File(work,MODES[index]+".native.log");if(f.isFile())try(RandomAccessFile in=new RandomAccessFile(f,"r")){long len=in.length();int size=(int)Math.min(len,2048);in.seek(len-size);byte[] data=new byte[size];in.readFully(data);String[] lines=new String(data,StandardCharsets.UTF_8).trim().split("\\n");if(lines.length>0){String last=lines[lines.length-1];if(last.length()>200)last=last.substring(last.length()-200);status.setText(progress+" — "+last);}}catch(IOException ignored){}handler.postDelayed(this,2000);}};handler.postDelayed(diagPoll,2000);}
    }
    private void detach(){
        generation++;if(timeout!=null)handler.removeCallbacks(timeout);timeout=null;if(diagPoll!=null)handler.removeCallbacks(diagPoll);diagPoll=null;
        if(connection!=null){try{unbindService(connection);}catch(Exception ignored){}connection=null;}
        if(workerPid>0&&workerPid!=android.os.Process.myPid())android.os.Process.killProcess(workerPid);workerPid=0;
    }
    private String diagnostics(boolean ok){
        StringBuilder out=new StringBuilder();
        if(index<0||index>=MODES.length||work==null)return "";
        if(!ok||index==3||index==4||index==6){
            File f=new File(work,MODES[index]+".native.log");
            if(f.isFile())try(RandomAccessFile in=new RandomAccessFile(f,"r")){
                long len=in.length();int limit=96*1024;out.append("\n--- NATIVE LOG ").append(MODES[index]).append(" ---\n");
                if(len>limit){byte[] first=new byte[8192];in.readFully(first);out.append(new String(first,StandardCharsets.UTF_8)).append("\n... [środek logu pominięty] ...\n");in.seek(len-(limit-8192));}
                byte[] buf=new byte[(int)(len-in.getFilePointer())];in.readFully(buf);out.append(new String(buf,StandardCharsets.UTF_8)).append("\n--- END NATIVE LOG ---\n");
            }catch(IOException e){out.append("\nBłąd odczytu diagnostyki: ").append(e);}
        }
        if(!ok&&Build.VERSION.SDK_INT>=30&&workerPid>0){try{
            android.app.ActivityManager am=getSystemService(android.app.ActivityManager.class);
            for(android.app.ApplicationExitInfo info:am.getHistoricalProcessExitReasons(getPackageName(),workerPid,3)){
                if(info.getTimestamp()+2000<workerStartedAt)continue;
                out.append("\nAndroid exit: pid=").append(info.getPid()).append(" reason=").append(info.getReason()).append(" status=").append(info.getStatus()).append(" description=").append(info.getDescription()).append("\n");
                if(Build.VERSION.SDK_INT>=31&&info.getReason()==android.app.ApplicationExitInfo.REASON_CRASH_NATIVE){
                    try(InputStream trace=info.getTraceInputStream()){
                        if(trace!=null){ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] part=new byte[4096];int k;boolean truncated=false;while((k=trace.read(part))!=-1){if(bytes.size()+k>256*1024){truncated=true;break;}bytes.write(part,0,k);}
                            byte[] raw=bytes.toByteArray();out.append("Native tombstone bytes: ").append(raw.length).append(truncated?" (truncated)":"").append("\n");
                            // Extract readable paths / symbols from the binary tombstone for quick diagnosis.
                            StringBuilder ascii=new StringBuilder();int count=0;for(byte b:raw){int v=b&255;if(v>=32&&v<=126){if(ascii.length()<512)ascii.append((char)v);}else{if(ascii.length()>=6&&count<100){String str=ascii.toString();if(str.contains(".so")||str.contains("ggml")||str.contains("whisper")||str.contains("SIG")||str.contains("fault")||str.contains("Adreno")){out.append("trace: ").append(str).append("\n");count++;}}ascii.setLength(0);}}
                            if(!truncated&&raw.length>0)out.append("Native tombstone base64: ").append(android.util.Base64.encodeToString(raw,android.util.Base64.NO_WRAP)).append("\n");
                        }else out.append("Native tombstone not available\n");
                    }catch(Exception e){out.append("Native tombstone unavailable: ").append(e).append("\n");}
                }break;
            }
        }catch(Throwable e){out.append("\nExit info niedostępne: ").append(e);}}
        return out.toString();
    }
    private static String transcript(String text){
        String marker="\nTranskrypcja:\n";int pos=text.indexOf(marker);
        return pos<0?null:text.substring(pos+marker.length()).trim();
    }
    private static String[] words(String text){
        String s=text.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{M}\\p{N}]+"," ").trim();
        return s.isEmpty()?new String[0]:s.split("\\s+");
    }
    // Word edit distance relative to the CPU output, not human-reference WER.
    private static double wordDivergence(String reference,String candidate){
        String[] r=words(reference),c=words(candidate);
        if(r.length==0||r.length>4096||c.length>4096)return Double.NaN;
        int[] prev=new int[c.length+1],cur=new int[c.length+1];
        for(int j=0;j<=c.length;j++)prev[j]=j;
        for(int i=1;i<=r.length;i++){cur[0]=i;for(int j=1;j<=c.length;j++)cur[j]=Math.min(Math.min(prev[j]+1,cur[j-1]+1),prev[j-1]+(r[i-1].equals(c[j-1])?0:1));int[] tmp=prev;prev=cur;cur=tmp;}
        return prev[c.length]/(double)r.length;
    }
    private void complete(boolean ok,String text){
        String diag=diagnostics(ok);detach();
        String outcome=ok?"OK":"BŁĄD";String quality="";
        if(ok&&index<3){String t=transcript(text);if(t!=null&&words(t).length>0){cpuReference=t;cpuReferenceMode=MODES[index];quality="\nReferencja CPU zapisana: "+cpuReferenceMode+"\n";}}
        if(ok&&(index==3||index==4||index==6)){
            String t=transcript(text);
            double diff=cpuReference==null||t==null?Double.NaN:wordDivergence(cpuReference,t);
            if(Double.isNaN(diff)){outcome="NIEZWERYFIKOWANY";quality="\nBrak użytecznej referencji CPU; poprawność tekstu niepotwierdzona.\n";}
            else{quality=String.format(Locale.ROOT,"\nRozbieżność słów względem %s: %.1f%% (próg %.0f%%)\n",cpuReferenceMode,100*diff,100*MAX_WORD_DIVERGENCE);if(diff>MAX_WORD_DIVERGENCE){outcome="BŁĄD TEKSTU";quality+="Wynik wydajności niekwalifikowany: transkrypcja odbiega od referencji.\n";}else quality+="Zgodność z CPU w przyjętym progu; nie jest to dowód dokładności względem nagrania.\n";}
        }
        if(outcome.equals("OK"))passed++;else if(outcome.equals("NIEZWERYFIKOWANY"))unverified++;else failed++;
        log(text+quality+diag+"\n=== "+MODES[index]+" | "+outcome+" ===\n");
        if(cancelled.get()){finishSuite();return;}progress="Przerwa przed następnym testem: "+cooldownMs/1000+" s";status.setText(progress);nextTask=this::next;handler.postDelayed(nextTask,cooldownMs);
    }
    private void stop(){cancelled.set(true);if(preparing){status.setText("Anulowanie przygotowania…");return;}if(connection!=null){String diag=diagnostics(false);detach();log("\nTest "+MODES[index]+" przerwany przez użytkownika.\n"+diag);}finishSuite();}
    private void finishSuite(){if(!running)return;detach();if(nextTask!=null)handler.removeCallbacks(nextTask);nextTask=null;running=false;preparing=false;progress=cancelled.get()?"Przerwano":"Zakończono";log("\nPODSUMOWANIE: OK="+passed+", BŁĄD="+failed+", POMINIĘTE="+skipped+", NIEZWERYFIKOWANE="+unverified+(cancelled.get()?", PRZERWANO":"")+"\nMediaTek: tylko enkoder, wyniki nieporównywalne wprost z pełną transkrypcją.\n");archiveNativeLogs();deleteWork();refresh();}
    private void archiveNativeLogs(){
        if(work==null)return;
        File[] logs=work.listFiles((dir,name)->name.endsWith(".native.log"));
        if(logs==null||logs.length==0)return;
        File dest=new File(getFilesDir(),"last-native");
        if(!dest.isDirectory()&&!dest.mkdirs()){log("Nie można zachować logów natywnych.\n");return;}
        File[] old=dest.listFiles();if(old!=null)for(File f:old)if(f.isFile())f.delete();
        for(File f:logs){
            File target=new File(dest,f.getName());
            if(!f.renameTo(target)){
                try(InputStream in=new FileInputStream(f);OutputStream out=new FileOutputStream(target)){
                    byte[] buf=new byte[65536];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);
                }catch(IOException e){log("Błąd archiwizacji "+f.getName()+": "+e+"\n");}
            }
        }
        log("Pełne logi natywne: przycisk Zapisz logi natywne ZIP.\n");
    }
    private void deleteWork(){if(work!=null){File[] files=work.listFiles();if(files!=null)for(File f:files)f.delete();work.delete();}}
    @Override protected void onDestroy(){destroyed=true;cancelled.set(true);detach();if(nextTask!=null)handler.removeCallbacks(nextTask);if(!preparing)deleteWork();super.onDestroy();}
    private static class SampleComplete extends Exception{}
}
