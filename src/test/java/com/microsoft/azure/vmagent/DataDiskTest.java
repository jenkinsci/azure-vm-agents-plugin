package com.microsoft.azure.vmagent;

import static org.hamcrest.MatcherAssert.assertThat;
import static org.hamcrest.Matchers.is;

import hudson.util.FormValidation;
import org.junit.jupiter.api.Test;

class DataDiskTest {

    @Test
    void ultraAndPremiumV2DisksAreDeployedWithoutCaching() {
        assertThat(new DataDisk(64, "ReadOnly", "UltraSSD_LRS").getDeployedDiskCache(), is("None"));
        assertThat(new DataDisk(64, "ReadOnly", "PremiumV2_LRS").getDeployedDiskCache(), is("None"));
        assertThat(new DataDisk(64, "ReadOnly", "Premium_LRS").getDeployedDiskCache(), is("ReadOnly"));
        assertThat(new DataDisk(64, "ReadOnly", "UltraSSD_LRS").isUltra(), is(true));
        assertThat(new DataDisk(64, null, null).isUltra(), is(false));
    }

    @Test
    void ultraDisksAreOfferedAndCachingIsRejectedForThem() {
        DataDisk.DescriptorImpl descriptor = new DataDisk.DescriptorImpl();

        assertThat(descriptor.doFillStorageAccountTypeItems().stream().anyMatch(o -> o.value.equals("UltraSSD_LRS")),
                is(true));
        assertThat(descriptor.doCheckStorageAccountType("UltraSSD_LRS", "ReadOnly").kind,
                is(FormValidation.Kind.ERROR));
        assertThat(descriptor.doCheckStorageAccountType("UltraSSD_LRS", "None").kind, is(FormValidation.Kind.OK));
    }
}
