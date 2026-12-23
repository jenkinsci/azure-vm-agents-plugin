package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import org.junit.jupiter.api.Test;

class LeakedResourcesTest {

    @Test
    void aVMOwnsItsOwnResources() {
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent1"), is(true));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent1NIC"), is(true));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent1IPName"), is(true));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent1_DataDisk1"), is(true));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "Agent1_OsDisk_1_0123abcd"), is(true));
    }

    @Test
    void aVMDoesNotOwnTheResourcesOfAnotherWhoseNameStartsWithItsOwn() {
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent10"), is(false));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent10NIC"), is(false));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent10_DataDisk1"), is(false));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "old-agent1NIC"), is(false));
    }
}
