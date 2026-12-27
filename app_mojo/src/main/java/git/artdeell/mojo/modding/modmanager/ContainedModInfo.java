package git.artdeell.mojo.modding.modmanager;

import android.util.Log;

import java.io.File;
import java.util.ArrayList;
import java.util.List;

import me.andreasmelone.basicmodinfoparser.modfile.ModFile;
import me.andreasmelone.basicmodinfoparser.platform.BasicModInfo;
import me.andreasmelone.basicmodinfoparser.platform.Platform;

public class ContainedModInfo extends ModInfo {
    public ModFile modFile;
    public final BasicModInfo basicModInfo;
    private List<BasicModInfo> mAllBasicInfos;
    private Platform mCachedPlatform;

    public ContainedModInfo(File jarFile, ModFile modFile, BasicModInfo basicModInfo, String extraSearchTerms) {
        super(jarFile, extraSearchTerms);
        this.modFile = modFile;
        this.basicModInfo = basicModInfo;
    }

    public synchronized List<BasicModInfo> getAllBasicInfos(Platform platform) {
        if(mAllBasicInfos != null && mCachedPlatform == platform) return mAllBasicInfos;
        List<BasicModInfo> infos = new ArrayList<>();
        infos.add(basicModInfo);
        try {
            List<ModFile> innerJars = modFile.getJarInJars();
            if(innerJars != null) {
                for(ModFile innerJar : innerJars) {
                    try {
                        BasicModInfo[] innerInfos = innerJar.getInfo(platform);
                        for(BasicModInfo info : innerInfos) infos.add(info);
                    }catch(RuntimeException e) {
                        Log.w("ContainedModInfo", "Failed to parse jar-in-jar of " + jarFile.getName(), e);
                    }
                }
            }
        }catch(RuntimeException e) {
            Log.w("ContainedModInfo", "Failed to extract jar-in-jar of " + jarFile.getName(), e);
        }
        mAllBasicInfos = infos;
        mCachedPlatform = platform;
        return infos;
    }
}
