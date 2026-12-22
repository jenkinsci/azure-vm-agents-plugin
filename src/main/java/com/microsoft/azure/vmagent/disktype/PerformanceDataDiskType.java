package com.microsoft.azure.vmagent.disktype;

import edu.umd.cs.findbugs.annotations.CheckForNull;
import hudson.util.FormValidation;
import org.apache.commons.lang3.StringUtils;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.QueryParameter;
import org.kohsuke.stapler.verb.POST;

/**
 * A type of disk whose IOPS and throughput are set apart from its size, and that has no caching.
 */
public abstract class PerformanceDataDiskType extends DataDiskType {

    private static final long serialVersionUID = 1L;

    private Integer iops;

    private Integer throughputMBps;

    @Override
    @CheckForNull
    public Integer getIops() {
        return iops;
    }

    @DataBoundSetter
    public void setIops(Integer iops) {
        this.iops = iops == null || iops <= 0 ? null : iops;
    }

    @Override
    @CheckForNull
    public Integer getThroughputMBps() {
        return throughputMBps;
    }

    @DataBoundSetter
    public void setThroughputMBps(Integer throughputMBps) {
        this.throughputMBps = throughputMBps == null || throughputMBps <= 0 ? null : throughputMBps;
    }

    /**
     * The descriptor of a type of disk whose performance can be set.
     */
    public abstract static class PerformanceDataDiskTypeDescriptor extends DataDiskTypeDescriptor {

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // only checks the number
        public FormValidation doCheckIops(@QueryParameter String value) {
            return checkPerformance(value);
        }

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // only checks the number
        public FormValidation doCheckThroughputMBps(@QueryParameter String value) {
            return checkPerformance(value);
        }

        static FormValidation checkPerformance(String value) {
            if (StringUtils.isBlank(value)) {
                return FormValidation.ok();
            }
            try {
                if (Integer.parseInt(value.trim()) >= 1) {
                    return FormValidation.ok();
                }
            } catch (NumberFormatException e) {
                // reported below
            }
            return FormValidation.error("Must be a whole number greater than 0, or empty for the default");
        }
    }
}
