package git.artdeell.mojo.modding.modplatforms.api;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.util.Log;
import android.widget.Toast;

import com.kdt.mcgui.ProgressLayout;

import java.io.File;
import java.io.IOException;
import java.net.MalformedURLException;
import java.net.URL;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;

import git.artdeell.mojo.MojoApplication;
import git.artdeell.mojo.R;
import git.artdeell.mojo.Tools;
import git.artdeell.mojo.downloader.Downloader;
import git.artdeell.mojo.downloader.TaskMetadata;
import git.artdeell.mojo.instances.Instance;
import git.artdeell.mojo.modding.modmanager.ModDependencyChecker;
import git.artdeell.mojo.modding.modmanager.ModInfo;
import git.artdeell.mojo.modding.modmanager.ModScanner;
import git.artdeell.mojo.modding.modplatforms.models.ModDependency;
import git.artdeell.mojo.modding.modplatforms.models.ModDetail;
import git.artdeell.mojo.modding.modplatforms.models.ModDownload;
import git.artdeell.mojo.modding.modplatforms.models.SearchFilters;
import git.artdeell.mojo.tasks.mojson.mirrors.DownloadMirror;
import git.artdeell.mojo.utils.FileUtils;
import git.artdeell.mojo.utils.lifecycle.ContextExecutor;
import git.artdeell.mojo.utils.lifecycle.ContextExecutorTask;

public class ModInstaller {
    public interface Callback {
        void onInstalled(File mod);
    }
    // TODO: Do we even need this?
    static class ModsDownloader extends Downloader {
        ModsDownloader() {
            super(ProgressLayout.MOD_INSTALL);
        }

        void download(ArrayList<TaskMetadata> tasks) throws IOException, InterruptedException {
            runDownloads(tasks);
        }
    }

    public static void install(Context context, Instance to, ModdingApi api, ModDetail detail, int versionIndex, Callback callback) throws IOException {
        if(detail == null || detail.isModpack) {
            Log.e("ModInstaller", "Cannot install mod: null or modpack");
            return;
        }
        if(detail.downloads == null || detail.downloads.length < 1) {
            throw new IllegalArgumentException("Corrupted mod details");
        }
        if(versionIndex < 0 || versionIndex >= detail.downloads.length) {
            throw new IllegalArgumentException("Incorrect mod version");
        }

        ModDownload downloader = detail.downloads[versionIndex];
        File modsDir = new File(to.getGameDirectory(), "mods");
        FileUtils.ensureDirectory(modsDir);
        if(downloader.fileName == null) {
            throw new IllegalArgumentException("Installing mods without fileName isn't supported yet");
        }
        String fileName = FileUtils.escapeFileName(downloader.fileName);
        File target = new File(modsDir, fileName);
        ProgressLayout.setProgress(ProgressLayout.MOD_INSTALL, 0, R.string.mod_manager_deps_resolving);

        MojoApplication.sExecutorService.execute(() -> {
            try {
                SearchFilters filters = new SearchFilters();
                if(to.moddingData != null) {
                    filters.mcVersion = to.moddingData.gameVersion;
                    filters.modLoader = to.moddingData.getLoaderName();
                }
                ArrayList<ModDownload> dependencies = resolveDependencies(api, detail, downloader, filters);
                if(dependencies.isEmpty()) {
                    startDownload(context, to, modsDir, target, downloader, dependencies, callback);
                } else {
                    notifyAndInstall(context, to, modsDir, target, downloader, dependencies, callback);
                }
            }catch(RuntimeException e) {
                Log.e("ModInstaller", "Failed to resolve mod dependencies", e);
                ProgressLayout.clearProgress(ProgressLayout.MOD_INSTALL);
                Tools.showErrorRemote(e);
            }
        });
    }

    private static ArrayList<ModDownload> resolveDependencies(ModdingApi api, ModDetail detail, ModDownload root, SearchFilters filters) {
        ArrayList<ModDownload> resolved = new ArrayList<>();
        if(api == null) return resolved;
        Set<String> visited = new HashSet<>();
        if(detail.id != null) visited.add(detail.id.toLowerCase(Locale.ROOT));
        if(root.versionId != null) visited.add(root.versionId.toLowerCase(Locale.ROOT));
        Deque<ModDownload> queue = new ArrayDeque<>();
        queue.add(root);
        int iterations = 0;
        while(!queue.isEmpty() && iterations < 64) {
            ModDownload current = queue.poll();
            iterations++;
            if(current.dependencies == null) continue;
            for(ModDependency dependency : current.dependencies) {
                if(dependency == null || !dependency.required) continue;
                String key = dependency.projectId != null ? dependency.projectId : dependency.versionId;
                if(key == null) continue;
                key = key.toLowerCase(Locale.ROOT);
                if(!visited.add(key)) continue;
                ModDownload dependencyDownload = api.resolveDependency(detail, dependency, filters);
                if(dependencyDownload == null) {
                    Log.w("ModInstaller", "Failed to resolve dependency " + dependency);
                    continue;
                }
                if(dependencyDownload.versionId != null) {
                    visited.add(dependencyDownload.versionId.toLowerCase(Locale.ROOT));
                }
                resolved.add(dependencyDownload);
                queue.add(dependencyDownload);
            }
        }
        return resolved;
    }

    private static void notifyAndInstall(Context context, Instance to, File modsDir, File target,
                                         ModDownload root, ArrayList<ModDownload> dependencies, Callback callback) {
        StringBuilder namesBuilder = new StringBuilder();
        for(int i = 0; i < dependencies.size(); i++) {
            if(i > 0) namesBuilder.append('\n');
            ModDownload dependency = dependencies.get(i);
            namesBuilder.append(dependency.fileName != null ? dependency.fileName : dependency.versionName);
        }
        final String dependencyNames = namesBuilder.toString();
        ContextExecutor.execute(new ContextExecutorTask() {
            @Override
            public void executeWithActivity(Activity activity) {
                new AlertDialog.Builder(activity)
                        .setTitle(R.string.mod_manager_deps_confirm_title)
                        .setMessage(activity.getString(R.string.mod_manager_deps_confirm_message,
                                dependencies.size(), dependencyNames))
                        .setPositiveButton(android.R.string.ok,
                                (dialog, which) -> startDownload(context, to, modsDir, target, root, dependencies, callback))
                        .setNegativeButton(android.R.string.cancel,
                                (dialog, which) -> ProgressLayout.clearProgress(ProgressLayout.MOD_INSTALL))
                        .setOnCancelListener(dialog -> ProgressLayout.clearProgress(ProgressLayout.MOD_INSTALL))
                        .show();
            }

            @Override
            public void executeWithApplication(Context applicationContext) {
                Toast.makeText(applicationContext,
                        applicationContext.getString(R.string.mod_manager_deps_installing_toast,
                                dependencies.size(), dependencyNames), Toast.LENGTH_LONG).show();
                startDownload(context, to, modsDir, target, root, dependencies, callback);
            }
        });
    }

    private static void startDownload(Context context, Instance to, File modsDir, File target,
                                      ModDownload root, ArrayList<ModDownload> dependencies, Callback callback) {
        MojoApplication.sExecutorService.execute(() ->
                performInstall(context, to, modsDir, target, root, dependencies, callback));
    }

    private static void performInstall(Context context, Instance to, File modsDir, File target,
                                       ModDownload root, ArrayList<ModDownload> dependencies, Callback callback) {
        try {
            LinkedHashMap<String, TaskMetadata> tasksByPath = new LinkedHashMap<>();
            addDownloadTask(tasksByPath, modsDir, root);
            for(ModDownload dependency : dependencies) {
                addDownloadTask(tasksByPath, modsDir, dependency);
            }
            ProgressLayout.setProgress(ProgressLayout.MOD_INSTALL, 0, R.string.global_waiting);
            ArrayList<TaskMetadata> tasks = new ArrayList<>(tasksByPath.values());
            new ModsDownloader().download(tasks);

            if(to.moddingData != null) {
                ProgressLayout.setProgress(ProgressLayout.MOD_INSTALL, 0, R.string.mod_manager_checking_dependencies);
                List<ModInfo> modInfos = ModScanner.findMods(modsDir, to.moddingData.platform);
                if(modInfos != null) {
                    ModDependencyChecker.Result result = ModDependencyChecker.checkAndDisable(modInfos, to.moddingData);
                    if(result.hasMissing()) ModDependencyChecker.showReport(result);
                }
            }
            Tools.runOnUiThread(() -> callback.onInstalled(target));
        }catch(InterruptedException e) {
            Thread.currentThread().interrupt();
        }catch(IOException | RuntimeException e) {
            Log.e("ModInstaller", "Failed to install mod", e);
            Tools.showErrorRemote(e);
        }finally {
            ProgressLayout.clearProgress(ProgressLayout.MOD_INSTALL);
        }
    }

    private static void addDownloadTask(LinkedHashMap<String, TaskMetadata> tasksByPath,
                                        File modsDir, ModDownload download) throws MalformedURLException {
        if(download == null || download.fileName == null || download.versionUrl == null) return;
        String fileName = FileUtils.escapeFileName(download.fileName);
        File target = new File(modsDir, fileName);
        String targetPath = target.getAbsolutePath();
        if(tasksByPath.containsKey(targetPath)) return;
        File disabledTarget = new File(modsDir, fileName + ".disabled");
        if(disabledTarget.exists() && !target.exists()) disabledTarget.renameTo(target);
        tasksByPath.put(targetPath, new TaskMetadata(target,
                new URL(download.versionUrl),
                download.fileSize > 0 ? download.fileSize : -1,
                download.versionHash,
                DownloadMirror.DOWNLOAD_CLASS_NONE));
    }
}
