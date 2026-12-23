package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import com.microsoft.azure.vmagent.util.Constants;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LeakedResourcesTest {

    @Test
    void aVMOwnsItsOwnResources() {
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent1", Map.of()), is(true));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent1NIC", Map.of()), is(true));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent1IPName", Map.of()), is(true));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent1_DataDisk1", Map.of()), is(true));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "Agent1_OsDisk_1_0123abcd", Map.of()), is(true));
    }

    @Test
    void aVMDoesNotOwnTheResourcesOfAnotherWhoseNameStartsWithItsOwn() {
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent10", Map.of()), is(false));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent10NIC", Map.of()), is(false));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "agent10_DataDisk1", Map.of()), is(false));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent1", "old-agent1NIC", Map.of()), is(false));
    }

    @Test
    void aVMOwnsOnlyTheResourcesTaggedWithIt() {
        Map<String, String> tags = Map.of(Constants.AZURE_VM_NAME_TAG_NAME, "agent925aa0");
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent925aa0", "agent925aa0NIC", tags), is(true));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent925aa0", "anyName", tags), is(true));
        // a VM of another template whose name starts with this one's
        Map<String, String> other = Map.of(Constants.AZURE_VM_NAME_TAG_NAME, "agent925aa0ae4ba70");
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent925aa0", "agent925aa0ae4ba70NIC", other), is(false));
        assertThat(AzureVMAgentCleanUpTask.isResourceOf("agent925aa0", "agent925aa0ae4ba70", Map.of()), is(false));
    }
}
