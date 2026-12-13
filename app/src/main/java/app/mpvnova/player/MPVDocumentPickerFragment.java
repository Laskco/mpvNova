package app.mpvnova.player;

import android.app.Activity;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;

import androidx.annotation.NonNull;
import androidx.fragment.app.Fragment;

import is.xyz.filepicker.DocumentPickerFragment;

public class MPVDocumentPickerFragment extends DocumentPickerFragment {

    public interface OnRootUpListener {
        void onRootUpRequested();
    }

    public MPVDocumentPickerFragment() {
        super();
    }

    public MPVDocumentPickerFragment(@NonNull Uri root) {
        super(root);
    }

    @NonNull
    public static MPVDocumentPickerFragment newInstance(@NonNull Uri root) {
        MPVDocumentPickerFragment fragment = new MPVDocumentPickerFragment();
        Bundle args = new Bundle();
        args.putString(ARG_ROOT, root.toString());
        fragment.setArguments(args);
        return fragment;
    }

    @Override
    public void onClickCheckable(@NonNull View view, @NonNull FileViewHolder vh) {
        if (mListener != null) {
            mListener.onDocumentPicked(vh.file, false);
        }
    }

    @Override
    protected int getIconResource(@NonNull Uri uri) {
        if (isDir(uri))
            return R.drawable.ic_folder_white_48dp;
        if (Utils.isLikelyMediaPath(getName(uri)))
            return R.drawable.round_play_arrow_24;
        return R.drawable.ic_file_open_48dp;
    }

    @Override
    public boolean onLongClickCheckable(@NonNull View view, @NonNull DirViewHolder vh) {
        if (mListener != null) {
            mListener.onDocumentPicked(vh.file, true);
            return true;
        }
        return false;
    }

    @Override
    public void onClickHeader(@NonNull View view, @NonNull HeaderViewHolder viewHolder) {
        if (isBackTop()) {
            Fragment parent = getParentFragment();
            if (parent instanceof OnRootUpListener) {
                ((OnRootUpListener) parent).onRootUpRequested();
                return;
            }
        }
        super.onClickHeader(view, viewHolder);
    }

    public boolean isBackTop() {
        return mCurrentPath == null || mCurrentPath.equals(getRoot());
    }

    @Override
    public void onChangePath(Uri file) {
        if (file == null) {
            return;
        }
        String location = file.equals(getRoot()) ? "" : getName(file);
        Fragment parent = getParentFragment();
        Activity activity = getActivity();
        if (parent instanceof MPVFilePickerFragment.OnLocationChangedListener) {
            ((MPVFilePickerFragment.OnLocationChangedListener) parent).onLocationChanged(location);
        } else if (activity instanceof MPVFilePickerFragment.OnLocationChangedListener) {
            ((MPVFilePickerFragment.OnLocationChangedListener) activity).onLocationChanged(location);
        }
    }
}
