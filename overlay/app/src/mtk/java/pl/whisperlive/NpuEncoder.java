package pl.whisperlive;
import android.content.Context;
import android.os.SystemClock;
import com.google.ai.edge.litert.Accelerator;
import com.google.ai.edge.litert.CompiledModel;
import com.google.ai.edge.litert.TensorBuffer;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public final class NpuEncoder {
    public static String run(Context a,String path,float[] mel,AtomicBoolean cancel) throws Exception {
        long init=SystemClock.elapsedRealtime();
        // AOT MT6878 graph; do not silently substitute the GGML CPU model.
        CompiledModel.Options options=new CompiledModel.Options(Accelerator.NPU);
        try(CompiledModel model=CompiledModel.create(path,options,null)){
            List<TensorBuffer> in=model.createInputBuffers("encode"),out=model.createOutputBuffers("encode");
            try{
                if(in.size()!=1||out.isEmpty())throw new IllegalStateException("Nieoczekiwany format encode");
                in.get(0).writeFloat(mel);
                model.run(in,out,"encode"); // warm-up
                double initSec=(SystemClock.elapsedRealtime()-init)/1000.;
                PowerMeter meter=new PowerMeter(a);meter.start();long begin=SystemClock.elapsedRealtime();int n=0;
                try{while(n<100 && (n<5 || SystemClock.elapsedRealtime()-begin<15000)){
                    if(cancel.get())throw new InterruptedException();model.run(in,out,"encode");float[] y=out.get(0).readFloat();if(y.length==0||!Float.isFinite(y[0]))throw new IllegalStateException("Nieprawidłowy wynik");n++;
                }}finally{meter.stop();}
                double sec=(SystemClock.elapsedRealtime()-begin)/1000.;
                return String.format(Locale.ROOT,"LiteRT MT6878 / żądany NPU (rzeczywisty offload wymaga potwierdzenia logami)\nTylko enkoder Whisper Tiny, 30 s mel\nInit + warm-up: %.3f s\nIteracje: %d\nŚrednio: %.3f ms/encode\n",initSec,n,1000*sec/n)+meter.summary(n*30.);
            }finally{for(TensorBuffer b:in)b.close();for(TensorBuffer b:out)b.close();}
        }
    }
}
