package app.mpvnova.player;

import android.app.Activity;
import android.os.Bundle;
import android.view.View;
import android.widget.ProgressBar;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.ActionBar;
import androidx.appcompat.app.AppCompatActivity;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.RecyclerView;

import is.xyz.filepicker.FilePickerFragment;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;

public class MPVFilePickerFragment extends FilePickerFragment {

    public enum SortMode {
        NAME_ASC,
        DATE_DESC,
        SIZE_DESC
    }

    public interface OnLocationChangedListener {
        void onLocationChanged(@NonNull String location);
    }

    public interface OnPermissionGrantedListener {
        void onStoragePermissionGranted();
    }

    public interface OnBeforeNavigateListener {
        void onBeforeNavigateToDirectory(@NonNull File nextDir);
    }

    public interface OnFileLongClickListener {
        void onFileLongClicked(@NonNull File file);
    }

    private static final String STATE_ROOT_PATH = "mpv_picker_root_path";
    private static final String STATE_ROOT_LABEL = "mpv_picker_root_label";
    private static final String STATE_SORT_MODE = "mpv_picker_sort_mode";

    private File rootPath = new File("/");
    private String rootLabel = "";
    private SortMode sortMode = SortMode.NAME_ASC;
    private String searchQuery = "";

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        if (savedInstanceState != null) {
            String savedRoot = savedInstanceState.getString(STATE_ROOT_PATH);
            if (savedRoot != null) {
                rootPath = new File(savedRoot);
            }
            String savedLabel = savedInstanceState.getString(STATE_ROOT_LABEL);
            if (savedLabel != null) {
                rootLabel = savedLabel;
            }
            String savedSort = savedInstanceState.getString(STATE_SORT_MODE);
            if (savedSort != null) {
                try {
                    sortMode = SortMode.valueOf(savedSort);
                } catch (IllegalArgumentException ignored) {
                    sortMode = SortMode.NAME_ASC;
                }
            }
        }
        super.onCreate(savedInstanceState);
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putString(STATE_ROOT_PATH, rootPath.getPath());
        outState.putString(STATE_ROOT_LABEL, rootLabel);
        outState.putString(STATE_SORT_MODE, sortMode.name());
    }

    public @NonNull SortMode getSortMode() {
        return sortMode;
    }

    public void setSortMode(@NonNull SortMode mode) {
        if (this.sortMode == mode) {
            return;
        }
        this.sortMode = mode;
        if (mCurrentPath != null && getContext() != null && mAdapter != null && hasPermission(mCurrentPath)) {
            refresh(mCurrentPath);
        }
    }

    public void setSearchQuery(@Nullable String query) {
        String normalized = query == null ? "" : query.trim();
        if (this.searchQuery.equals(normalized)) {
            return;
        }
        this.searchQuery = normalized;
        reapplyClientFilter();
    }

    public void setSearchQuerySilently(@Nullable String query) {
        this.searchQuery = query == null ? "" : query.trim();
    }

    @Nullable
    @Override
    protected List<File> applyClientFilter(@Nullable List<File> data) {
        if (data == null || searchQuery.isEmpty()) {
            return data;
        }
        String needle = searchQuery.toLowerCase(Locale.ROOT);
        List<File> filtered = new ArrayList<>(data.size());
        for (File file : data) {
            if (file.getName().toLowerCase(Locale.ROOT).contains(needle)) {
                filtered.add(file);
            }
        }
        return filtered;
    }

    @Override
    protected void sortFiles(@NonNull List<File> files) {
        if (getClass() != MPVFilePickerFragment.class) {
            // Let subclasses keep their compareFiles override.
            super.sortFiles(files);
            return;
        }
        IdentityHashMap<File, Boolean> cached = cachedDirectoryFlags(files);
        IdentityHashMap<File, Boolean> directories;
        if (cached != null) {
            directories = cached;
        } else {
            directories = new IdentityHashMap<>(files.size());
            for (File file : files)
                directories.put(file, file.isDirectory());
        }
        final IdentityHashMap<File, Long> modifiedTimes;
        final IdentityHashMap<File, Long> fileSizes;
        if (sortMode == SortMode.DATE_DESC) {
            modifiedTimes = new IdentityHashMap<>(files.size());
            fileSizes = null;
            for (File file : files) {
                modifiedTimes.put(file, file.lastModified());
            }
        } else if (sortMode == SortMode.SIZE_DESC) {
            modifiedTimes = null;
            fileSizes = new IdentityHashMap<>(files.size());
            for (File file : files) {
                fileSizes.put(file, Boolean.TRUE.equals(directories.get(file)) ? 0L : file.length());
            }
        } else {
            modifiedTimes = null;
            fileSizes = null;
        }
        Collections.sort(files, (lhs, rhs) -> {
            final boolean ldir = Boolean.TRUE.equals(directories.get(lhs));
            final boolean rdir = Boolean.TRUE.equals(directories.get(rhs));
            if (ldir != rdir)
                return rdir ? 1 : -1;
            if (modifiedTimes != null) {
                final long lmod = modifiedTimes.get(lhs);
                final long rmod = modifiedTimes.get(rhs);
                if (lmod != rmod) {
                    return Long.compare(rmod, lmod);
                }
            } else if (fileSizes != null && !ldir) {
                final long lsize = fileSizes.get(lhs);
                final long rsize = fileSizes.get(rhs);
                if (lsize != rsize) {
                    return Long.compare(rsize, lsize);
                }
            }
            return naturalCompare(lhs.getName(), rhs.getName());
        });
    }

    @Override
    public void onBindViewHolder(@NonNull DirViewHolder vh, int position, @NonNull File data) {
        super.onBindViewHolder(vh, position, data);
        ProgressBar progressBar = vh.watchProgress;
        View watchedBadge = vh.watchedBadge;
        if (progressBar == null && watchedBadge == null) {
            return;
        }
        if (isDir(data)) {
            if (progressBar != null) progressBar.setVisibility(View.GONE);
            if (watchedBadge != null) watchedBadge.setVisibility(View.GONE);
            return;
        }
        WatchedStatus status = WatchedStatusStore.lookupLocalFile(data);
        if (status != null && status.isWatched()) {
            if (watchedBadge != null) watchedBadge.setVisibility(View.VISIBLE);
            if (progressBar != null) progressBar.setVisibility(View.GONE);
        } else if (status != null && status.isInProgress()) {
            if (watchedBadge != null) watchedBadge.setVisibility(View.GONE);
            if (progressBar != null) {
                progressBar.setProgress(status.progressPercent());
                progressBar.setVisibility(View.VISIBLE);
            }
        } else {
            if (watchedBadge != null) watchedBadge.setVisibility(View.GONE);
            if (progressBar != null) progressBar.setVisibility(View.GONE);
        }
    }

    @Override
    protected void refresh(@NonNull File nextPath) {
        if (mCurrentPath != null && !isSamePath(mCurrentPath, nextPath)) {
            Fragment parent = getParentFragment();
            if (parent instanceof OnBeforeNavigateListener) {
                ((OnBeforeNavigateListener) parent).onBeforeNavigateToDirectory(nextPath);
            }
        }
        super.refresh(nextPath);
    }

    public void notifyWatchIndicatorsChanged() {
        if (mAdapter != null) {
            RecyclerView.Adapter<?> adapter = mAdapter;
            int count = adapter.getItemCount();
            if (count > 0) {
                adapter.notifyItemRangeChanged(0, count);
            }
        }
    }

    @Override
    public void onClickCheckable(@NonNull View v, @NonNull FileViewHolder vh) {
        if (mListener != null) {
            mListener.onFilePicked(vh.file);
        }
    }

    @Override
    protected int getIconResource(@NonNull File file) {
        if (isDir(file))
            return R.drawable.ic_network_folder;
        String name = file.getName();
        int dot = name.lastIndexOf('.');
        String ext = dot >= 0 ? name.substring(dot + 1).toLowerCase(java.util.Locale.ROOT) : "";
        if (Utils.INSTANCE.getAUDIO_EXTENSIONS().contains(ext))
            return R.drawable.ic_media_audio;
        if (Utils.isLikelyMediaPath(name))
            return R.drawable.ic_media_video;
        if (ext.equals("srt") || ext.equals("ass") || ext.equals("ssa") || ext.equals("vtt") || ext.equals("sub"))
            return R.drawable.ic_media_subtitles;
        return R.drawable.ic_media_file;
    }

    @Override
    public boolean onLongClickCheckable(@NonNull View v, @NonNull DirViewHolder vh) {
        if (mListener != null) {
            mListener.onDirPicked(vh.file);
            return true;
        }
        return false;
    }

    @Override
    public boolean onLongClickFile(@NonNull View v, @NonNull FileViewHolder vh) {
        if (vh.file == null) {
            return false;
        }
        Fragment parent = getParentFragment();
        if (parent instanceof OnFileLongClickListener) {
            ((OnFileLongClickListener) parent).onFileLongClicked(vh.file);
            return true;
        }
        return false;
    }

    public File currentDirectory() {
        return mCurrentPath;
    }

    @Override
    protected void onPermissionGranted(@NonNull File requestedPath) {
        Fragment parent = getParentFragment();
        Activity activity = getActivity();
        if (parent instanceof OnPermissionGrantedListener) {
            ((OnPermissionGrantedListener) parent).onStoragePermissionGranted();
        } else if (activity instanceof OnPermissionGrantedListener) {
            ((OnPermissionGrantedListener) activity).onStoragePermissionGranted();
        } else {
            super.onPermissionGranted(requestedPath);
        }
    }

    @NonNull
    @Override
    public File getRoot() {
        return rootPath;
    }

    public void setRoot(@NonNull File path) {
        rootPath = path;
    }

    public void setRootLabel(@NonNull String label) {
        rootLabel = label;
    }

    public boolean isBackTop() {
        return mCurrentPath == null || isSamePath(mCurrentPath, getRoot());
    }

    public void reloadCurrentDirectory() {
        if (mCurrentPath != null && getContext() != null && mAdapter != null && hasPermission(mCurrentPath)) {
            refresh(mCurrentPath);
        }
    }

    private @NonNull String makeRelative(@NonNull String path) {
        String head = getRoot().toString();
        if (path.equals(head))
            return rootLabel.isEmpty() ? head : rootLabel;
        if (!head.endsWith("/"))
            head += "/";
        String relative = path.startsWith(head) ? path.substring(head.length()) : path;
        return rootLabel.isEmpty() ? relative : rootLabel + " / " + relative;
    }

    @Override
    public void onChangePath(File file) {
        if (file == null) {
            return;
        }
        String location = makeRelative(file.getPath());
        Activity activity = getActivity();
        if (activity instanceof AppCompatActivity) {
            ActionBar bar = ((AppCompatActivity) activity).getSupportActionBar();
            if (bar != null) {
                bar.setSubtitle(location);
            }
        }
        Fragment parent = getParentFragment();
        if (parent instanceof OnLocationChangedListener) {
            ((OnLocationChangedListener) parent).onLocationChanged(location);
        } else if (activity instanceof OnLocationChangedListener) {
            ((OnLocationChangedListener) activity).onLocationChanged(location);
        }
    }
}
