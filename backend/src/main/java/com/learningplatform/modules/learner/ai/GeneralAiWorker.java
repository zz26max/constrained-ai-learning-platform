package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.tutoring.provider.TutoringProvider;
import jakarta.annotation.PreDestroy;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Single-consumer general queue. Network execution never happens inside a database transaction. */
@Component
public class GeneralAiWorker {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(GeneralAiWorker.class);
    private final AiGeneralStore store;
    private final GeneralAiAdapter adapter;
    private final TutoringProvider provider;
    private final boolean enabled,cleanup;
    private final ThreadPoolExecutor pool=new ThreadPoolExecutor(1,1,0,TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(16),r->{var t=new Thread(r,"general-ai-worker");t.setDaemon(true);return t;},
            new ThreadPoolExecutor.AbortPolicy());
    private volatile boolean ready;
    private final java.util.Set<String> scheduled=ConcurrentHashMap.newKeySet();

    GeneralAiWorker(AiGeneralStore store,GeneralAiAdapter adapter,TutoringProvider provider,
            @Value("${AI_WORKER_ENABLED:true}") boolean enabled,
            @Value("${AI_RETENTION_CLEANUP_ENABLED:false}") boolean cleanup){
        this.store=store;this.adapter=adapter;this.provider=provider;this.enabled=enabled;this.cleanup=cleanup;
    }
    @EventListener(ApplicationReadyEvent.class)
    public synchronized void recover(){
        if(!enabled||!adapter.anyOpened()||ready)return;
        try{store.recoverRunning();ready=true;}
        catch(RuntimeException e){ready=false;LOG.warn("General AI startup recovery failed ({})",e.getClass().getSimpleName());}
    }
    @Scheduled(fixedDelayString="${AI_QUEUE_SCAN_MS:1000}")
    public void scan(){
        if(!enabled||!adapter.anyOpened())return;
        if(!ready){recover();if(!ready)return;}
        store.expirePending();
        for(String id:store.queued()){
            if(!scheduled.add(id))continue;
            try{pool.execute(()->{try{execute(id);}finally{scheduled.remove(id);}});}
            catch(RejectedExecutionException full){scheduled.remove(id);break;}
        }
    }
    @Scheduled(fixedDelayString="${AI_RETENTION_SCAN_MS:3600000}")
    public void retention(){if(cleanup)store.purgeExpired();}
    @PreDestroy public void close(){ready=false;pool.shutdownNow();}

    /** Idempotent atomic claim; test fixtures may drive the worker directly with scheduling disabled. */
    public void execute(String id){
        if(!store.claim(id))return;
        var latest=new AtomicReference<GeneralAiAdapter.Execution>();
        var denied=new AtomicReference<String>();
        try{
            var outcome=AiProviderExecution.run(provider::available,
                    ()->{var pre=adapter.prepare(id);latest.set(pre.execution());denied.set(pre.error());return pre.execution();},
                    ()->{String reason=adapter.reserve(id,latest.get());denied.set(reason);return reason==null;},
                    execution->provider.generate(execution.prepared().context()),
                    output->store.recordUsage(id,output.inputTokens(),output.outputTokens()),
                    (execution,output)->execution.scene().accepts(execution.prepared(),output));
            if(outcome.state()==AiProviderExecution.State.ACCEPTED){
                adapter.deliver(id,latest.get(),outcome.output());
            }else{
                var error=denied.get()!=null?denied.get():outcome.error();
                store.fail(id,error==null?"POLICY_REJECTED":error);
            }
        }catch(RuntimeException e){
            LOG.warn("General AI request failed ({})",e.getClass().getSimpleName());
            store.fail(id,"INTERNAL_ERROR");
        }
    }
}
