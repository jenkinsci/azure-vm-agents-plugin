package com.microsoft.azure.vmagent;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;

import org.junit.jupiter.api.Test;

class SpotEvictionListenerTest {

    @Test
    void evictedAgentIsRemoved() throws Exception {
        SpotEvictionListener listener = spy(new SpotEvictionListener());
        AzureVMAgent agent = mock(AzureVMAgent.class);
        doReturn(true).when(listener).isEvicted(agent);

        listener.handleOffline(agent);

        verify(agent).blockCleanUpAction();
        verify(agent).deprovision(any());
    }

    @Test
    void agentWhoseVirtualMachineStillExistsIsKept() throws Exception {
        SpotEvictionListener listener = spy(new SpotEvictionListener());
        AzureVMAgent agent = mock(AzureVMAgent.class);
        doReturn(false).when(listener).isEvicted(agent);

        listener.handleOffline(agent);

        verify(agent, never()).deprovision(any());
    }

    @Test
    void agentIsKeptWhenAzureCannotBeAsked() throws Exception {
        SpotEvictionListener listener = spy(new SpotEvictionListener());
        AzureVMAgent agent = mock(AzureVMAgent.class);
        doThrow(new IllegalStateException("no access")).when(listener).isEvicted(agent);

        listener.handleOffline(agent);

        verify(agent, never()).deprovision(any());
    }
}
