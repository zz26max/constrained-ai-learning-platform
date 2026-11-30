package com.learningplatform.modules.learner.ai;

import com.learningplatform.modules.tutoring.provider.TutoringProvider;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

/** Tests the real worker entry points; persistence/recovery semantics are covered in MySQL integration tests. */
class GeneralAiWorkerLifecycleTest {
    @Test void disabledWorkerOrUnopenedScenesDoNotRecoverOrSchedule() {
        var store=mock(AiGeneralStore.class);
        var adapter=mock(GeneralAiAdapter.class);
        var provider=mock(TutoringProvider.class);
        when(adapter.anyOpened()).thenReturn(true);
        var disabled=new GeneralAiWorker(store,adapter,provider,false,false);
        try {
            disabled.recover();disabled.scan();disabled.retention();
            verifyNoInteractions(store,provider);
        } finally {disabled.close();}
        when(adapter.anyOpened()).thenReturn(false);
        var unopened=new GeneralAiWorker(store,adapter,provider,true,false);
        try {
            unopened.recover();unopened.scan();unopened.retention();
            verifyNoInteractions(store,provider);
        } finally {unopened.close();}
    }

    @Test void recoveryFailureBlocksScanThenRetryRecoversAndProcessesQueuedOnlyOnce()throws Exception {
        var store=mock(AiGeneralStore.class);
        var adapter=mock(GeneralAiAdapter.class);
        var provider=mock(TutoringProvider.class);
        var scene=mock(GeneralAiScene.class);
        var context=TutoringProvider.Context.general("ask",100,List.of("concept"),"只读边界",
                "trusted scene instruction","合成问题",List.of("合成资料"),List.of());
        var execution=new GeneralAiAdapter.Execution(scene,new GeneralAiScene.Prepared("v1",context,List.of()));
        var output=new TutoringProvider.Output("concept",1,"合成建议","try_and_report",10,15);
        var called=new CountDownLatch(1);var release=new CountDownLatch(1);var delivered=new CountDownLatch(1);
        String queued="queued-fixture";
        when(adapter.anyOpened()).thenReturn(true);
        when(store.recoverRunning()).thenThrow(new IllegalStateException("isolated recovery fixture")).thenReturn(1);
        when(store.queued()).thenReturn(List.of(queued));
        when(store.claim(queued)).thenReturn(true,false);
        when(provider.available()).thenReturn(true);
        when(adapter.prepare(queued)).thenReturn(new GeneralAiAdapter.Preparation(execution,null));
        when(scene.accepts(execution.prepared(),output)).thenReturn(true);
        when(provider.generate(context)).thenAnswer(invocation->{
            called.countDown();
            if(!release.await(10,TimeUnit.SECONDS))throw new IllegalStateException("provider fixture timeout");
            return output;
        });
        doAnswer(invocation->{delivered.countDown();return null;}).when(adapter).deliver(queued,execution,output);
        var worker=new GeneralAiWorker(store,adapter,provider,true,false);
        try {
            worker.recover(); // ApplicationReadyEvent path; first recovery fails.
            verify(store).recoverRunning();
            verify(store,never()).queued();
            verifyNoInteractions(provider);
            worker.scan(); // Actual scheduled entry retries recovery and schedules the queued request.
            assertThat(called.await(5,TimeUnit.SECONDS)).isTrue();
            worker.scan(); // Same queued ID while the first generation is in progress.
            worker.recover(); // Already ready; must not recover running work again.
            verify(store,times(2)).recoverRunning();
            verify(store,times(2)).expirePending();
            verify(store,times(2)).queued();
            verify(store,times(1)).claim(queued);
            verify(provider,times(1)).generate(context);
            release.countDown();
            assertThat(delivered.await(5,TimeUnit.SECONDS)).isTrue();
            // A late delivery attempt cannot generate again once the atomic claim is lost.
            worker.execute(queued);
            verify(store,times(2)).claim(queued);
            verify(adapter,times(1)).reserve(queued,execution);
            verify(store,times(1)).recordUsage(queued,10,15);
            verify(adapter,times(1)).deliver(queued,execution,output);
            verify(provider,times(1)).generate(context);
        } finally {release.countDown();worker.close();}
    }
}
