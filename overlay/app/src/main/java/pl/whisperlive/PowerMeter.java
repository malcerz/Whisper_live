package pl.whisperlive;
import android.content.*;
import android.os.*;
import java.util.Locale;

final class PowerMeter {
    private final Context c; private final BatteryManager b;
    private volatile boolean active; private Thread worker;
    private double joules,validSeconds; private int samples; private boolean charging;private double tempStart,tempEnd;
    PowerMeter(Context c){this.c=c;b=c.getSystemService(BatteryManager.class);}
    private Intent status(){return c.registerReceiver(null,new IntentFilter(Intent.ACTION_BATTERY_CHANGED));}
    private double temp(){Intent i=status();return i==null?Double.NaN:i.getIntExtra(BatteryManager.EXTRA_TEMPERATURE,-1000)/10.0;}
    void start(){active=true;tempStart=temp();worker=new Thread(()->{
        long last=SystemClock.elapsedRealtime();
        while(active){try{Thread.sleep(500);}catch(InterruptedException ignored){}long now=SystemClock.elapsedRealtime();
            Intent i=status();if(i!=null&&b!=null){int v=i.getIntExtra(BatteryManager.EXTRA_VOLTAGE,0);int cur=b.getIntProperty(BatteryManager.BATTERY_PROPERTY_CURRENT_NOW);int plug=i.getIntExtra(BatteryManager.EXTRA_PLUGGED,0);if(plug!=0)charging=true;
                if(plug==0&&v>0&&cur!=Integer.MIN_VALUE&&cur!=0){double dt=(now-last)/1000.;joules+=Math.abs((double)cur)*v/1e9*dt;validSeconds+=dt;samples++;}}
            last=now;
        }
    },"battery-sampler");worker.start();}
    void stop(){active=false;if(worker!=null){worker.interrupt();try{worker.join();}catch(InterruptedException ignored){}worker=null;tempEnd=temp();}}
    String summary(double audioSec){String t=String.format(Locale.ROOT,"Temperatura baterii: %.1f -> %.1f C\n",tempStart,tempEnd);if(charging||samples<2||validSeconds<=0)return t+"Energia: N/D (ładowanie lub brak wiarygodnych próbek)\n";double mwh=joules/3.6;return t+String.format(Locale.ROOT,"Moc całego telefonu: %.3f W\nEnergia: %.3f mWh\nEnergia/min audio: %.3f mWh\nPróbki: %d (%.2f s)\n",joules/validSeconds,mwh,mwh*60/audioSec,samples,validSeconds);}
}
