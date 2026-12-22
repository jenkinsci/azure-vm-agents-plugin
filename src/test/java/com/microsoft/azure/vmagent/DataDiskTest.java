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

    @Test
    void performanceIsOnlyForPremiumV2AndUltraDisks() {
        DataDisk.DescriptorImpl descriptor = new DataDisk.DescriptorImpl();
        assertThat(descriptor.doCheckIops("5000", "UltraSSD_LRS").kind, is(FormValidation.Kind.OK));
        assertThat(descriptor.doCheckIops("", "UltraSSD_LRS").kind, is(FormValidation.Kind.OK));
        assertThat(descriptor.doCheckIops("0", "UltraSSD_LRS").kind, is(FormValidation.Kind.ERROR));
        assertThat(descriptor.doCheckThroughputMBps("lots", "PremiumV2_LRS").kind, is(FormValidation.Kind.ERROR));
        assertThat(descriptor.doCheckThroughputMBps("200", "Premium_LRS").kind, is(FormValidation.Kind.WARNING));

        DataDisk premium = new DataDisk(64, null, "Premium_LRS");
        premium.setIops(5000);
        assertThat(premium.hasPerformance(), is(false));
        DataDisk ultra = new DataDisk(64, null, "UltraSSD_LRS");
        assertThat(ultra.hasPerformance(), is(false));
        ultra.setThroughputMBps(200);
        assertThat(ultra.hasPerformance(), is(true));
        ultra.setThroughputMBps(0);
        assertThat(ultra.getThroughputMBps() == null, is(true));
    }
}
