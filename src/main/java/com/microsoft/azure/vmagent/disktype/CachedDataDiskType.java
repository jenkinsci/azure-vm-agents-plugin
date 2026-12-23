package com.microsoft.azure.vmagent.disktype;

import com.azure.resourcemanager.compute.models.CachingTypes;
import hudson.util.ListBoxModel;
import org.apache.commons.lang3.StringUtils;
import org.kohsuke.stapler.DataBoundSetter;
import org.kohsuke.stapler.verb.POST;

/**
 * A type of disk that can be cached on the host.
 */
public abstract class CachedDataDiskType extends DataDiskType {

    private static final long serialVersionUID = 1L;

    private String diskCache;

    @Override
    public String getDiskCache() {
        return StringUtils.isBlank(diskCache) ? CachingTypes.NONE.toString() : diskCache;
    }

    @DataBoundSetter
    public void setDiskCache(String diskCache) {
        this.diskCache = StringUtils.trimToNull(diskCache);
    }

    /**
     * The descriptor of a type of disk that can be cached.
     */
    public abstract static class CachedDataDiskTypeDescriptor extends DataDiskTypeDescriptor {

        @POST
        @SuppressWarnings("lgtm[jenkins/no-permission-check]") // a fixed list
        public ListBoxModel doFillDiskCacheItems() {
            ListBoxModel model = new ListBoxModel();
            model.add(CachingTypes.NONE.toString());
            model.add(CachingTypes.READ_ONLY.toString());
            model.add(CachingTypes.READ_WRITE.toString());
            return model;
        }
    }
}
