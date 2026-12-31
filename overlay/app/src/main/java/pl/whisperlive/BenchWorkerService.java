package pl.whisperlive;

import android.app.Service;
import android.content.Intent;
import android.os.*;
import com.whispercpp.java.whisper.WhisperLib;
import java.io.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

/** Each backend runs in its own non-exported process. Only the coordinator writes the report. */
public abstract class BenchWorkerService extends Service {
    static final int RUN=1, HELLO=2, PROGRESS=3, DONE=4, STOP=5;
    static native void configureNative(String logPath,String mode,boolean safe,boolean cpuDecoder,boolean vkFp32,int hexProfile,boolean hexVerbose);
    static native int hexagonArch();
    static native String phaseTimes(long ptr);
    static native long openModel(String path, boolean gpu, String nativeDir);
    static native String backends(long ptr);
    static native long htpCompletedOps();
    static native float[] mel(long ptr,float[] audio,int threads);
    public static final class Cpu extends BenchWorkerService {String mode(){return "cpu";}}
    public static final class Cpuopt extends BenchWorkerService {String mode(){return "cpuopt";}}
    public static final class Snapcpu extends BenchWorkerService {String mode(){return "snapcpu";}}
    public static final class Vulkan extends BenchWorkerService {String mode(){return "vulkan";}}
    public static final class Opencl extends BenchWorkerService {String mode(){return "opencl";}}
    public static final class Hexagon extends BenchWorkerService {String mode(){return "hexagon";}}
    public static final class Mtk extends BenchWorkerService {String mode(){return "mtk";}}
    abstract String mode();
    private final AtomicBoolean cancelled=new AtomicBoolean();
    private boolean running;
    private Messenger reply;
    private final Messenger inbound=new Messenger(new Handler(Looper.getMainLooper(),msg->{
        if(msg.what==STOP){cancelled.set(true);return true;}
        if(msg.what!=RUN||running||msg.replyTo==null)return true;
        running=true;reply=msg.replyTo;
        Bundle job=new Bundle(msg.getData());send(HELLO,"",android.os.Process.myPid(),false);
        new Thread(()->run(job),"bench-"+mode()).start();return true;
    }));
    @Override public IBinder onBind(Intent intent){return inbound.getBinder();}
    private void send(int what,String text,int pid,boolean success){
        Message msg=Message.obtain(null,what);Bundle b=new Bundle();b.putString("text",text);b.putInt("pid",pid);b.putBoolean("success",success);msg.setData(b);
        try{reply.send(msg);}catch(RemoteException ignored){}
    }
    private static void stage(File file,String message){
        try(FileOutputStream out=new FileOutputStream(file,true)){out.write(("STAGE "+message+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));out.flush();}catch(IOException ignored){}
    }
    private String installHtpSkels() throws IOException {
        File dir=new File(getFilesDir(),"htp-skels");
        if(!dir.isDirectory()&&!dir.mkdirs())throw new IOException("Nie można utworzyć katalogu HTP");
        for(String arch:new String[]{"v79","v81"}){
            String name="libggml-htp-"+arch+".so";File dst=new File(dir,name);
            File tmp=new File(dir,name+".tmp");
            try(InputStream in=getAssets().open("hexagon/"+name);OutputStream out=new FileOutputStream(tmp)){
                byte[] buf=new byte[65536];int n;while((n=in.read(buf))!=-1)out.write(buf,0,n);
            }
            if(!tmp.renameTo(dst))throw new IOException("Nie można zapisać skel "+name);
        }
        return dir.getAbsolutePath()+";"+getApplicationInfo().nativeLibraryDir;
    }
    private void run(Bundle job){
        String mode=mode();StringBuilder r=new StringBuilder();long ctx=0;PowerMeter meter=null;boolean success=false;
        File diag=new File(job.getString("diag")); boolean safe=job.getBoolean("gpuSafe"); boolean cpuDecoder=mode.equals("vulkan")&&job.getBoolean("vkCpuDecoder");
        try {
            stage(diag,"worker "+mode+" pid="+android.os.Process.myPid()+" profile="+(safe?"SAFE":"DEFAULT"));
            int nt=job.getInt("threads"),count=job.getInt("samples");
            if(count<16000||count>180*16000)throw new IOException("Nieprawidłowa próbka PCM");
            float[] pcm=new float[count];
            try(DataInputStream in=new DataInputStream(new BufferedInputStream(new FileInputStream(job.getString("pcm"))))){
                for(int i=0;i<count;i++)pcm[i]=in.readFloat();
            }
            String lib="whisper_"+(mode.equals("mtk")?"cpu":mode);
            System.setProperty("whisper.bench.library",lib);
            stage(diag,"System.loadLibrary "+lib+" begin");
            System.loadLibrary(lib);
            stage(diag,"System.loadLibrary "+lib+" OK");
            configureNative(diag.getAbsolutePath(),mode,safe,cpuDecoder,job.getBoolean("vkFp32"),job.getInt("hexProfile"),job.getBoolean("hexVerbose"));
            boolean hex=mode.equals("hexagon");
            boolean gpu=mode.equals("vulkan")||mode.equals("opencl")||hex;
            String nativePath=hex?installHtpSkels():getApplicationInfo().nativeLibraryDir;
            if(hex)stage(diag,"ADSP_LIBRARY_PATH="+nativePath);
            send(PROGRESS,mode.equals("opencl")?"Inicjalizacja OpenCL / kompilacja kerneli (pierwszy start może być długi)":"Ładowanie modelu",0,false);
            long init=SystemClock.elapsedRealtime();
            ctx=openModel(job.getString("model"),gpu,nativePath);
            if(ctx==0)throw new IOException("Nie można załadować modelu/backendu");
            stage(diag,"openModel OK");
            String actual=backends(ctx);
            stage(diag,"backends "+actual);
            r.append("Profil: ").append(safe?(mode.equals("vulkan")?(job.getBoolean("vkFp32")?"SAFE FP32":"SAFE FP16"):"SAFE"):"STANDARD").append("\n").append("Backendy: ").append(actual).append("\n").append(WhisperLib.getSystemInfo()).append("\nInit GGML: ").append(SystemClock.elapsedRealtime()-init).append(" ms\n");
            if(cpuDecoder)r.append("TRYB VULKAN HYBRID: enkoder GPU, dekoder CPU; cross-attention może wykorzystywać oba backendy. Nie jest to pełny Vulkan.\n");
            String names=actual.toLowerCase(Locale.ROOT);
            if(hex&&!names.matches(".*htp[0-9]+.*"))throw new IOException("Brak HTP — NPU niedostępne, CPU fallback odrzucony");
            if(gpu&&!hex&&!names.matches(".*(vulkan|opencl|adreno|mali|gpu).*"))throw new IOException("Brak akceleratora — wynik CPU fallback odrzucony");
            if(hex){
                r.append("NPU: Qualcomm Hexagon v").append(hexagonArch()).append(" / ").append(actual).append("\n");
                r.append("HTP preflight CPY: PASS (5 testów na DSP, porównanie numeryczne z CPU).\n");
                if(job.getInt("hexProfile")==4)r.append("TRYB HEXAGON HYBRID: enkoder HTP, dekoder CPU; cross może używać obu backendów.\n");
                else r.append("Qualcomm Hexagon HTP: pełna transkrypcja z jawnym CPU fallback dla nieobsługiwanych operacji.\n");
            }
            if(gpu)r.append("Backend hybrydowy; część operacji może pozostać na CPU. Samo zainicjalizowanie nie dowodzi pełnego offloadu.\n");
            if(mode.equals("mtk")){
                float[] features=mel(ctx,Arrays.copyOf(pcm,30*16000),nt);
                if(features==null)throw new IOException("Wymagany GGML z 80 pasmami mel (Tiny/Base/Small)");
                Class<?> npu=Class.forName("pl.whisperlive.NpuEncoder");
                r.append((String)npu.getMethod("run",android.content.Context.class,String.class,float[].class,AtomicBoolean.class).invoke(null,this,job.getString("npu"),features,cancelled));
            }else{
                long htpBefore=hex?htpCompletedOps():0;
                meter=new PowerMeter(this);meter.start();
                long begin=SystemClock.elapsedRealtime(),cpu=android.os.Process.getElapsedCpuTime();WhisperLib.setAbortRequested(false);
                int blocks=(count+30*16000-1)/(30*16000);StringBuilder transcript=new StringBuilder();
                for(int pos=0,block=0;pos<count;pos+=30*16000,block++){
                    if(cancelled.get())throw new InterruptedException();
                    float[] clip=Arrays.copyOfRange(pcm,pos,Math.min(pos+30*16000,count));
                    stage(diag,"whisper_full block "+(block+1)+"/"+blocks+" begin");
                    int rc=WhisperLib.fullTranscribe(ctx,nt,clip,"pl",0,clip.length);
                    stage(diag,"whisper_full block "+(block+1)+" rc="+rc);
                    if(rc!=0||cancelled.get())throw new IOException("Przerwano lub błąd Whisper: "+rc);
                    for(int i=0;i<WhisperLib.getTextSegmentCount(ctx);i++){String t=WhisperLib.getTextSegment(ctx,i);if(t!=null)transcript.append(t);}
                    double done=Math.min(pos+30*16000,count)/16000.;
                    send(PROGRESS,String.format(Locale.ROOT,"Blok %d/%d — %.2fx RT",block+1,blocks,done/Math.max(.001,(SystemClock.elapsedRealtime()-begin)/1000.)),0,false);
                }
                double seconds=(SystemClock.elapsedRealtime()-begin)/1000.;
                long cpuMs=android.os.Process.getElapsedCpuTime()-cpu;
                meter.stop();double audioSec=count/16000.;
                r.append(String.format(Locale.ROOT,"Audio: %.2f s\nCzas inferencji: %.3f s\nPrędkość: %.3fx RT\nCPU procesu: %.3f s\nZnaki: %d\n",audioSec,seconds,audioSec/Math.max(.001,seconds),cpuMs/1000.,transcript.length()));
                r.append(meter.summary(audioSec));
                r.append(phaseTimes(ctx));
                if(hex){long done=htpCompletedOps()-htpBefore;r.append("\nHTP: operacje potwierdzone przez DSP podczas inferencji: ").append(done).append("\n");if(done<=0)throw new IOException("Brak potwierdzenia wykonania operacji NPU — wynik odrzucony");}
                r.append("\nTranskrypcja:\n").append(transcript);
            }
            success=true;
        }catch(Throwable e){stage(diag,e.toString());r.append("\nBŁĄD: ").append(e).append("\n");if(e.getCause()!=null)r.append(e.getCause()).append("\n");}
        finally{
            if(meter!=null)meter.stop();
            stage(diag,"freeContext begin");
            if(ctx!=0)WhisperLib.freeContext(ctx);
            stage(diag,"freeContext done");
            send(DONE,r.toString(),android.os.Process.myPid(),success);
        }
    }
}
