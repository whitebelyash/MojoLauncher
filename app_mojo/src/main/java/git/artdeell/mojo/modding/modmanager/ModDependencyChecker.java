package git.artdeell.mojo.modding.modmanager;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.util.Log;
import android.widget.Toast;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import git.artdeell.mojo.R;
import git.artdeell.mojo.modding.PlatformMetadata;
import git.artdeell.mojo.utils.FileUtils;
import git.artdeell.mojo.utils.lifecycle.ContextExecutor;
import git.artdeell.mojo.utils.lifecycle.ContextExecutorTask;
import me.andreasmelone.basicmodinfoparser.modfile.ModFile;
import me.andreasmelone.basicmodinfoparser.platform.BasicModInfo;
import me.andreasmelone.basicmodinfoparser.platform.Platform;
import me.andreasmelone.basicmodinfoparser.platform.dependency.Dependency;
import me.andreasmelone.basicmodinfoparser.platform.dependency.PresenceStatus;
import me.andreasmelone.basicmodinfoparser.platform.dependency.fabric.LooseSemanticVersion;
import me.andreasmelone.basicmodinfoparser.platform.dependency.forge.DependencySide;
import me.andreasmelone.basicmodinfoparser.platform.dependency.forge.ForgeDependency;
import me.andreasmelone.basicmodinfoparser.platform.dependency.forge.MavenVersion;
import me.andreasmelone.basicmodinfoparser.platform.dependency.version.Version;
import me.andreasmelone.basicmodinfoparser.platform.dependency.version.VersionRange;
import me.andreasmelone.basicmodinfoparser.platform.modinfo.StandardBasicModInfo;

public class ModDependencyChecker {
    public static class MissingDependency {
        public final Dependency dependency;
        public final PresenceStatus status;

        MissingDependency(Dependency dependency, PresenceStatus status) {
            this.dependency = dependency;
            this.status = status;
        }
    }

    public static class Result {
        private final Map<ModInfo, List<MissingDependency>> mMissing;

        Result(Map<ModInfo, List<MissingDependency>> missing) {
            this.mMissing = missing;
        }

        public boolean hasMissing() {
            return !mMissing.isEmpty();
        }

        public int getMissingCount() {
            return mMissing.size();
        }

        public String formatReport(Context context) {
            StringBuilder builder = new StringBuilder();
            for(Map.Entry<ModInfo, List<MissingDependency>> entry : mMissing.entrySet()) {
                ModInfo modInfo = entry.getKey();
                builder.append(context.getString(R.string.mod_manager_deps_report_mod,
                        getModName(modInfo), modInfo.jarFile.getName())).append('\n');
                for(MissingDependency missing : entry.getValue()) {
                    String modId = missing.dependency.getModId();
                    VersionRange<?> range = missing.dependency.getVersionRange();
                    if(missing.status == PresenceStatus.VERSION_MISMATCH && range != null) {
                        builder.append(context.getString(R.string.mod_manager_deps_report_version,
                                modId, range.getStringRepresentation()));
                    } else {
                        builder.append(context.getString(R.string.mod_manager_deps_report_missing, modId));
                    }
                    builder.append('\n');
                }
            }
            if(builder.length() > 0) {
                builder.append('\n');
                builder.append(context.getString(R.string.mod_manager_deps_report_suggestion));
            }
            return builder.toString();
        }
    }

    public static Result checkAndDisable(List<ModInfo> modInfos, PlatformMetadata metadata) {
        Result result = check(modInfos, metadata);
        for(ModInfo modInfo : result.mMissing.keySet()) {
            if(!modInfo.disabled) setModDisabled(modInfo, true);
        }
        return result;
    }

    public static Result check(List<ModInfo> modInfos, PlatformMetadata metadata) {
        if(modInfos == null || metadata == null || metadata.platform == null) {
            return new Result(Collections.<ModInfo, List<MissingDependency>>emptyMap());
        }
        Platform platform = metadata.platform;
        List<ContainedModInfo> enabledMods = new ArrayList<>();
        for(ModInfo modInfo : modInfos) {
            if(modInfo instanceof ContainedModInfo && !modInfo.disabled) {
                enabledMods.add((ContainedModInfo) modInfo);
            }
        }
        List<BasicModInfo> baseInfos = new ArrayList<>();
        baseInfos.add(new StandardBasicModInfo("java", "Java", null, null,
                Collections.<Dependency>emptyList(), null, platform));
        baseInfos.add(new StandardBasicModInfo("minecraft", "Minecraft",
                parseGameVersion(platform, metadata.gameVersion), null,
                Collections.<Dependency>emptyList(), null, platform));
        BasicModInfo loaderInfo = platform.createLoaderInfo(metadata.modloaderVersion).orElse(null);
        if(loaderInfo == null) {
            String loaderId = getLoaderId(platform);
            loaderInfo = new StandardBasicModInfo(loaderId, loaderId, null, null,
                    Collections.<Dependency>emptyList(), null, platform);
        }
        baseInfos.add(loaderInfo);

        Map<ModInfo, List<MissingDependency>> missing = new LinkedHashMap<>();
        Set<ContainedModInfo> unavailable = new HashSet<>();
        while(true) {
            List<BasicModInfo> availableInfos = new ArrayList<>(baseInfos);
            for(ContainedModInfo modInfo : enabledMods) {
                if(!unavailable.contains(modInfo)) {
                    availableInfos.addAll(modInfo.getAllBasicInfos(platform));
                }
            }
            boolean changed = false;
            for(ContainedModInfo modInfo : enabledMods) {
                if(unavailable.contains(modInfo)) continue;
                List<MissingDependency> modMissing = findMissingDependencies(modInfo, availableInfos, platform);
                if(!modMissing.isEmpty()) {
                    unavailable.add(modInfo);
                    missing.put(modInfo, modMissing);
                    changed = true;
                }
            }
            if(!changed) break;
        }
        return new Result(missing);
    }

    private static List<MissingDependency> findMissingDependencies(ContainedModInfo modInfo,
                                                                   List<BasicModInfo> availableInfos,
                                                                   Platform platform) {
        Map<String, MissingDependency> modMissing = new LinkedHashMap<>();
        for(BasicModInfo basicModInfo : modInfo.getAllBasicInfos(platform)) {
            List<Dependency> dependencies;
            try {
                dependencies = basicModInfo.getDependencies();
            }catch(RuntimeException e) {
                Log.w("ModDependencyChecker", "Failed to read dependencies of " + modInfo.jarFile.getName(), e);
                continue;
            }
            for(Dependency dependency : dependencies) {
                if(dependency == null || dependency.getModId() == null || !dependency.isMandatory()) continue;
                if(dependency instanceof ForgeDependency &&
                        ((ForgeDependency) dependency).getSide() == DependencySide.SERVER) continue;
                PresenceStatus status = dependency.isPresent(availableInfos);
                if(status.isSuccess()) continue;
                VersionRange<?> range = dependency.getVersionRange();
                String key = dependency.getModId().toLowerCase(Locale.ROOT) + "|" +
                        (range != null ? range.getStringRepresentation() : "");
                if(!modMissing.containsKey(key)) {
                    modMissing.put(key, new MissingDependency(dependency, status));
                }
            }
        }
        return new ArrayList<>(modMissing.values());
    }

    public static boolean setModDisabled(ModInfo modInfo, boolean disabled) {
        if(modInfo.disabled == disabled) return true;
        String path = modInfo.jarFile.getAbsolutePath();
        String newPath;
        if(disabled) {
            newPath = path + ".disabled";
        } else {
            if(!path.endsWith(".jar.disabled")) return false;
            newPath = path.substring(0, path.length() - ".disabled".length());
        }
        File newFile = new File(newPath);
        if(!modInfo.jarFile.renameTo(newFile)) return false;
        modInfo.jarFile = newFile;
        modInfo.disabled = disabled;
        if(modInfo instanceof ContainedModInfo) {
            try {
                ((ContainedModInfo) modInfo).modFile = ModFile.create(newFile);
            }catch(IOException e) {
                Log.w("ModDependencyChecker", "Failed to reopen " + newFile.getName(), e);
            }
        }
        return true;
    }

    public static void showReport(Result result) {
        if(result == null || !result.hasMissing()) return;
        ContextExecutor.execute(new ContextExecutorTask() {
            @Override
            public void executeWithActivity(Activity activity) {
                new AlertDialog.Builder(activity)
                        .setTitle(R.string.mod_manager_deps_report_title)
                        .setMessage(result.formatReport(activity))
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            }

            @Override
            public void executeWithApplication(Context applicationContext) {
                Toast.makeText(applicationContext,
                        applicationContext.getString(R.string.mod_manager_deps_disabled_toast, result.getMissingCount()),
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    private static Version<?> parseGameVersion(Platform platform, String gameVersion) {
        if(gameVersion == null) return null;
        if(platform == Platform.FABRIC || platform == Platform.QUILT) {
            return LooseSemanticVersion.parse(gameVersion).orElse(null);
        }
        return MavenVersion.parse(gameVersion).orElse(null);
    }

    private static String getLoaderId(Platform platform) {
        switch (platform) {
            case FABRIC: return "fabricloader";
            case QUILT: return "quilt_loader";
            case NEOFORGE: return "neoforge";
            default: return "forge";
        }
    }

    private static String getModName(ModInfo modInfo) {
        if(modInfo instanceof ContainedModInfo) {
            String name = ((ContainedModInfo) modInfo).basicModInfo.getName();
            if(name != null && !name.isEmpty()) return name;
        }
        String fileName = modInfo.jarFile.getName();
        if(fileName.endsWith(".disabled")) {
            fileName = fileName.substring(0, fileName.length() - ".disabled".length());
        }
        return FileUtils.removeExtension(fileName);
    }
}
