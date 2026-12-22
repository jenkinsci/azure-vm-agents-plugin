package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.spy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.microsoft.azure.vmagent.exceptions.AzureCloudException;
import com.microsoft.azure.vmagent.scaleset.ScaleSetInstance;
import hudson.slaves.OfflineCause;
import org.junit.jupiter.api.Test;

class SpotEvictionListenerTest {

    private static AzureVMAgent spotAgent() throws Exception {
        AzureVMAgent agent = mock(AzureVMAgent.class, RETURNS_DEEP_STUBS);
        when(agent.getNodeName()).thenReturn("spot-1");
        when(agent.getResourceGroupName()).thenReturn("agents-rg");
        when(agent.getTemplate().isSpotInstance()).thenReturn(true);
        when(agent.isCleanUpBlocked()).thenReturn(false);
        when(agent.getScaleSetInstance()).thenReturn(null);
        return agent;
    }

    private static AzureVMComputer computer(AzureVMAgent agent, boolean setOfflineByUser) {
        AzureVMComputer computer = mock(AzureVMComputer.class);
        when(computer.getNode()).thenReturn(agent);
        when(computer.isSetOfflineByUser()).thenReturn(setOfflineByUser);
        return computer;
    }

    @Test
    void evictedAgentIsRemovedWithoutTheTeardownOfARunningVirtualMachine() throws Exception {
        SpotEvictionListener listener = spy(new SpotEvictionListener());
        AzureVMAgent agent = spotAgent();
        when(agent.getServiceDelegate().virtualMachineExists("spot-1", "agents-rg")).thenReturn(false);
        doNothing().when(listener).remove(agent);

        listener.handleOffline(agent);

        verify(agent).blockCleanUpAction();
        verify(listener).remove(agent);
        verify(agent, never()).deprovision(any());
    }

    @Test
    void agentWhoseVirtualMachineStillExistsIsKept() throws Exception {
        SpotEvictionListener listener = spy(new SpotEvictionListener());
        AzureVMAgent agent = spotAgent();
        when(agent.getServiceDelegate().virtualMachineExists("spot-1", "agents-rg")).thenReturn(true);

        listener.handleOffline(agent);

        verify(listener, never()).remove(any());
    }

    @Test
    void agentIsKeptWhenAzureCannotBeAsked() throws Exception {
        SpotEvictionListener listener = spy(new SpotEvictionListener());
        AzureVMAgent agent = spotAgent();
        when(agent.getServiceDelegate().virtualMachineExists("spot-1", "agents-rg"))
                .thenThrow(AzureCloudException.create("no access"));

        listener.handleOffline(agent);

        verify(listener, never()).remove(any());
        verify(agent, never()).blockCleanUpAction();
    }

    @Test
    void agentWithoutACloudIsNotTakenForEvicted() throws Exception {
        AzureVMAgent agent = spotAgent();
        doReturn(null).when(agent).getServiceDelegate();

        assertThrows(AzureCloudException.class, () -> new SpotEvictionListener().isEvicted(agent));
    }

    @Test
    void onlyAgentsThatWentOfflineByThemselvesAreChecked() throws Exception {
        AzureVMAgent agent = spotAgent();
        OfflineCause closed = new OfflineCause.ChannelTermination(new java.io.IOException("closed"));

        assertThat(SpotEvictionListener.mayBeEvicted(computer(agent, false), closed), is(true));
        // a user took the agent offline before its channel closed: the cleanup task keeps those for investigation
        assertThat(SpotEvictionListener.mayBeEvicted(computer(agent, true), closed), is(false));
        assertThat(SpotEvictionListener.mayBeEvicted(computer(agent, false),
                new OfflineCause.UserCause(null, "investigating")), is(false));

        when(agent.getTemplate().isSpotInstance()).thenReturn(false);
        assertThat(SpotEvictionListener.mayBeEvicted(computer(agent, false), closed), is(false));
    }

    @Test
    void agentsOnScaleSetInstancesAreLeftToTheCleanUp() throws Exception {
        AzureVMAgent agent = spotAgent();
        when(agent.getScaleSetInstance()).thenReturn(new ScaleSetInstance("vmss-rg", "agents", "1"));
        OfflineCause closed = new OfflineCause.ChannelTermination(new java.io.IOException("closed"));

        assertThat(SpotEvictionListener.mayBeEvicted(computer(agent, false), closed), is(false));
    }
}
