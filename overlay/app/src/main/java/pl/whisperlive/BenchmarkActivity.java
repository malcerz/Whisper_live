package pl.whisperlive;

import android.app.Activity;
import android.content.*;
import android.net.Uri;
import android.os.*;
import android.view.WindowManager;
import android.widget.*;
import com.whispercpp.java.whisper.WhisperLib;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

public final class BenchmarkActivity extends Activity {
    static native long openModel(String path, boolean gpu, String nativeDir);
    static native String backends(long ptr);
    static native float[] mel(long ptr, float[] samples, int threads);
    private final AtomicBoolean cancelled = new AtomicBoolean();
    private volatile boolean running;
    private Uri model, audio, npuModel;
    private TextView result, chosen;
    private Button start, stop, pickModel, pickAudio, pickNpu, share;
    private Spinner threads, duration;
    private String report = "";
    private GithubUpdater updater;
    private static final String PREFS = "benchmark_settings";
    private static final String MODE = BuildConfig.BENCH;
    private static final int RATE=16000;
    @Override public void onCreate(Bundle b) {
        super.onCreate(b);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        LinearLayout l=new LinearLayout(this); l.setOrientation(1); l.setPadding(24,24,24,24);
        ScrollView s=new ScrollView(this); s.addView(l); setContentView(s);
        TextView title=new TextView(this); title.setTextSize(24); title.setText("Whisper Benchmark — "+MODE); l.addView(title);
        Button update=button(l,"Sprawdź aktualizację",()->updater.check(true));
        updater=new GithubUpdater(this,update,()->running);
        TextView version=new TextView(this);version.setText("Wersja "+updater.installedVersion());l.addView(version);
        chosen=new TextView(this); l.addView(chosen);
        pickModel=button(l,"Wybierz model GGML .bin",()->pick(1));
        pickAudio=button(l,"Wybierz audio (MP3/M4A/WAV)",()->pick(2));
        if(MODE.equals("mtk")) {
            pickNpu=button(l,"Wybierz Whisper Tiny .tflite MT6878",()->pick(3));
            TextView note=new TextView(this); note.setText("LiteRT/NeuroPilot: benchmark enkodera, nie pełna transkrypcja. Użyj także GGML Tiny do mel."); l.addView(note);
        }
        threads=spinner(l,"Wątki CPU",new String[]{"1","2","4","6","8"},3);
        duration=spinner(l,"Maksymalny czas audio [s]",new String[]{"30","60","120","180"},2);
        start=button(l,"START BENCHMARK",this::start);
        stop=button(l,"STOP",()->{cancelled.set(true); try {WhisperLib.setAbortRequested(true);}catch(Throwable ignored){}});
        share=button(l,"Udostępnij raport",()->{Intent i=new Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,report);startActivity(Intent.createChooser(i,"Raport"));});
        result=new TextView(this); result.setTextSize(15); result.setTextIsSelectable(true); l.addView(result);
        restoreSettings();
        refresh();
        updater.check(false);
    }
    private Button button(LinearLayout l,String text,Runnable r){Button b=new Button(this);b.setText(text);b.setAllCaps(false);b.setOnClickListener(v->r.run());l.addView(b);return b;}
    private Spinner spinner(LinearLayout l,String label,String[] items,int selected){TextView t=new TextView(this);t.setText(label);l.addView(t);Spinner s=new Spinner(this);s.setAdapter(new ArrayAdapter<>(this,android.R.layout.simple_spinner_dropdown_item,items));s.setSelection(selected);l.addView(s);return s;}
    private void pick(int id){Intent i=new Intent(Intent.ACTION_OPEN_DOCUMENT).setType("*/*").addCategory(Intent.CATEGORY_OPENABLE).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION);startActivityForResult(i,id);}
    @Override protected void onActivityResult(int id,int code,Intent data){
        super.onActivityResult(id,code,data);
        if(updater!=null&&updater.onActivityResult(id))return;
        if(code!=RESULT_OK||data==null||data.getData()==null||id<1||id>3)return;
        Uri uri=data.getData();
        try { getContentResolver().takePersistableUriPermission(uri,Intent.FLAG_GRANT_READ_URI_PERMISSION); }
        catch(SecurityException e){Toast.makeText(this,"Dostęp do pliku może wymagać ponownego wyboru po aktualizacji.",Toast.LENGTH_LONG).show();}
        if(id==1)model=uri;if(id==2)audio=uri;if(id==3)npuModel=uri;
        saveSettings();refresh();
    }
    private Uri savedUri(SharedPreferences prefs,String key){
        String value=prefs.getString(key,"");
        if(value.isEmpty())return null;
        Uri uri=Uri.parse(value);
        for(UriPermission permission:getContentResolver().getPersistedUriPermissions())
            if(permission.isReadPermission()&&uri.equals(permission.getUri()))return uri;
        return null;
    }
    private void restoreSettings(){
        SharedPreferences prefs=getSharedPreferences(PREFS,MODE_PRIVATE);
        model=savedUri(prefs,"model");audio=savedUri(prefs,"audio");npuModel=savedUri(prefs,"npu");
        threads.setSelection(Math.max(0,Math.min(4,prefs.getInt("threads",3))));
        duration.setSelection(Math.max(0,Math.min(3,prefs.getInt("duration",2))));
    }
    private void saveSettings(){
        getSharedPreferences(PREFS,MODE_PRIVATE).edit()
                .putString("model",model==null?"":model.toString())
                .putString("audio",audio==null?"":audio.toString())
                .putString("npu",npuModel==null?"":npuModel.toString())
                .putInt("threads",threads.getSelectedItemPosition())
                .putInt("duration",duration.getSelectedItemPosition()).apply();
    }
    @Override protected void onPause(){saveSettings();super.onPause();}
    private String name(Uri u){return u==null?"—":u.getLastPathSegment();}
    private void refresh(){chosen.setText("Model: "+name(model)+"\nAudio: "+name(audio)+(MODE.equals("mtk")?"\nTFLite: "+name(npuModel):""));start.setEnabled(!running&&model!=null&&audio!=null&&(!MODE.equals("mtk")||npuModel!=null));stop.setEnabled(running);pickModel.setEnabled(!running);pickAudio.setEnabled(!running);if(pickNpu!=null)pickNpu.setEnabled(!running);threads.setEnabled(!running);duration.setEnabled(!running);share.setEnabled(!report.isEmpty()&&!running);}
    private void show(String t){runOnUiThread(()->result.setText(t));}
    private File copy(Uri uri,String file) throws IOException{File f=new File(getCacheDir(),file);try(InputStream in=getContentResolver().openInputStream(uri);OutputStream out=new FileOutputStream(f)){if(in==null)throw new IOException("Nie można odczytać pliku");byte[] b=new byte[1024*1024];int n;while((n=in.read(b))!=-1){if(cancelled.get())throw new IOException("Anulowano");out.write(b,0,n);}}return f;}
    private void start(){if(running)return;if(updater.isRunning()){Toast.makeText(this,"Zakończ sprawdzanie lub pobieranie aktualizacji.",Toast.LENGTH_SHORT).show();return;}saveSettings();running=true;cancelled.set(false);report="";refresh();int nt=Integer.parseInt(threads.getSelectedItem().toString()),sec=Integer.parseInt(duration.getSelectedItem().toString());new Thread(()->runBench(nt,sec),"whisper-bench").start();}
    private void runBench(int nt,int sec){
        StringBuilder r=new StringBuilder("Whisper Bench "+updater.installedVersion()+" / "+MODE+"\n"+Build.MANUFACTURER+" "+Build.MODEL+" / Android "+Build.VERSION.RELEASE+" / "+(Build.VERSION.SDK_INT>=31?Build.SOC_MODEL:Build.HARDWARE)+"\nModel: "+name(model)+"\nAudio: "+name(audio)+"\nWątki: "+nt+"\n");
        long ctx=0;File f=null,nf=null;PowerMeter meter=null;
        try{
            show("Kopiowanie modelu / dekodowanie próbki…");
            f=copy(model,"bench.ggml"); if(MODE.equals("mtk"))nf=copy(npuModel,"bench.tflite");
            final float[] pcm=new float[sec*RATE];final int[] count={0};AtomicBoolean decodeStop=new AtomicBoolean();
            try{ImportedAudioDecoder.stream(this,audio,decodeStop,(a,n,d)->{if(cancelled.get())throw new InterruptedException();int k=Math.min(n,pcm.length-count[0]);System.arraycopy(a,0,pcm,count[0],k);count[0]+=k;if(count[0]==pcm.length)throw new SampleComplete();});}catch(SampleComplete done){}
            if(count[0]<RATE)throw new IOException("Za mało audio"); if(cancelled.get())throw new InterruptedException();
            System.loadLibrary("whisper"); boolean gpu=MODE.equals("vulkan")||MODE.equals("opencl")||MODE.equals("hexagon");
            long init=SystemClock.elapsedRealtime();ctx=openModel(f.getAbsolutePath(),gpu,getApplicationInfo().nativeLibraryDir);
            if(ctx==0)throw new IOException("Nie można załadować modelu/backendu");
            String actual=backends(ctx);r.append("Backendy zainicjalizowane: ").append(actual).append("\n").append(WhisperLib.getSystemInfo()).append("\nInit GGML: ").append(SystemClock.elapsedRealtime()-init).append(" ms\n");
            if(gpu&&!actual.toLowerCase(Locale.ROOT).matches(".*(vulkan|opencl|adreno|htp|hexagon|mali|gpu).*"))throw new IOException("Brak akceleratora — wynik CPU fallback odrzucony");
            if(gpu)r.append("Hybrydowy backend: operacje nieobsługiwane mogą pracować na CPU. Samo zainicjalizowanie nie dowodzi pełnego offloadu.\n");
            if(MODE.equals("mtk")){
                float[] clip=Arrays.copyOf(pcm,30*RATE);float[] features=mel(ctx,clip,nt);if(features==null)throw new IOException("Wymagany model 80-bin mel (Tiny/Base/Small)");
                Class<?> npu=Class.forName("pl.whisperlive.NpuEncoder");
                r.append((String)npu.getMethod("run",Activity.class,String.class,float[].class,AtomicBoolean.class).invoke(null,this,nf.getAbsolutePath(),features,cancelled));
            }else{
                // Same independent 30-second chunks and greedy decoding for every GGML build.
                int blocks=(count[0]+30*RATE-1)/(30*RATE); int chars=0;StringBuilder transcript=new StringBuilder();
                meter=new PowerMeter(this);meter.start();long begin=SystemClock.elapsedRealtime();long cpu=android.os.Process.getElapsedCpuTime();WhisperLib.setAbortRequested(false);
                for(int pos=0,block=0;pos<count[0];pos+=30*RATE,block++){
                    if(cancelled.get())throw new InterruptedException();
                    float[] clip=Arrays.copyOfRange(pcm,pos,Math.min(pos+30*RATE,count[0]));
                    int rc=WhisperLib.fullTranscribe(ctx,nt,clip,"pl",0,clip.length);
                    if(rc!=0||cancelled.get())throw new IOException("Przerwano lub błąd Whisper: "+rc);
                    for(int i=0;i<WhisperLib.getTextSegmentCount(ctx);i++){String t=WhisperLib.getTextSegment(ctx,i);if(t!=null){chars+=t.length();transcript.append(t);}}
                    long done=Math.min(pos+30*RATE,count[0]);double speed=(done/(double)RATE)/Math.max(.001,(SystemClock.elapsedRealtime()-begin)/1000.0);
                    show(String.format(Locale.ROOT,"Blok %d/%d — %.2fx RT",block+1,blocks,speed));
                }
                double seconds=(SystemClock.elapsedRealtime()-begin)/1000.0;long cpuMs=android.os.Process.getElapsedCpuTime()-cpu;
                meter.stop();double audioSec=count[0]/(double)RATE;
                r.append(String.format(Locale.ROOT,"Audio: %.2f s\nCzas inferencji: %.3f s\nPrędkość: %.3fx RT\nCPU procesu: %.3f s\nZnaki: %d\n",audioSec,seconds,audioSec/Math.max(.001,seconds),cpuMs/1000.,chars));
                r.append(meter.summary(audioSec)).append("\nTranskrypcja:\n").append(transcript);
            }
        }catch(Throwable e){r.append("\nBŁĄD / PRZERWANO: ").append(e).append("\n");if(e.getCause()!=null)r.append(e.getCause());}
        finally{if(meter!=null)meter.stop();if(ctx!=0)WhisperLib.freeContext(ctx);if(f!=null)f.delete();if(nf!=null)nf.delete();report=r.toString();running=false;runOnUiThread(()->{result.setText(report);refresh();});}
    }
    private static class SampleComplete extends Exception {}
    @Override protected void onDestroy(){cancelled.set(true);super.onDestroy();}
}
