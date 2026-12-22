package com.microsoft.azure.vmagent;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import com.microsoft.azure.vmagent.util.ExecutionEngine;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * An agent is kept while it is provisioned, such as while the init script of a scale set instance still runs once
 * the agent it started has connected.
 */
class ProvisioningAgentRetentionTest {

    @Test
    void anIdleAgentIsNotDeletedWhileItIsProvisioned() throws Exception {
        AzureVMComputer computer = mock(AzureVMComputer.class);
        AzureVMAgent agent = mock(AzureVMAgent.class);
        when(computer.getNode()).thenReturn(agent);
        when(agent.getNodeName()).thenReturn("agents_1");
        when(computer.isIdle()).thenReturn(true);
        when(computer.isOnline()).thenReturn(true);
        when(computer.getIdleStartMilliseconds())
                .thenReturn(System.currentTimeMillis() - TimeUnit.HOURS.toMillis(1));
        AzureVMCloudRetensionStrategy strategy = new AzureVMCloudRetensionStrategy(1);
        ExecutionEngine provisioning = mock(ExecutionEngine.class);
        AzureVMCloud.PROVISIONING_AGENTS.add("agents_1");
        try {
            strategy.check(computer, provisioning);
        } finally {
            AzureVMCloud.PROVISIONING_AGENTS.remove("agents_1");
        }
        verifyNoInteractions(provisioning);

        ExecutionEngine provisioned = mock(ExecutionEngine.class);
        strategy.check(computer, provisioned);
        verify(provisioned).executeAsync(any(), any());
    }
}
