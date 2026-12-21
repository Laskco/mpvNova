/*
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at http://mozilla.org/MPL/2.0/.
 */

package is.xyz.filepicker;

import app.mpvnova.player.R;
import app.mpvnova.player.TvNativeScrollbarRecyclerView;

import android.content.Context;
import android.content.res.TypedArray;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.util.SparseArray;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.view.OneShotPreDrawListener;
import androidx.fragment.app.Fragment;
import androidx.loader.app.LoaderManager;
import androidx.loader.content.Loader;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import java.io.File;
import java.util.HashMap;
import java.util.List;

/**
 * A fragment representing a list of Files.
 * <p/>
 * <p/>
 * Activities containing this fragment MUST implement the {@link
 * OnFilePickedListener}
 * interface.
 */
public abstract class AbstractFilePickerFragment<T> extends Fragment
        implements LoaderManager.LoaderCallbacks<List<T>>,
        LogicHandler<T> {

    private static final String STATE_CURRENT_PATH = "nnf_current_path";

    protected T mCurrentPath = null;
    protected OnFilePickedListener mListener;
    protected FileItemAdapter<T> mAdapter = null;
    protected RecyclerView recyclerView;
    protected LinearLayoutManager layoutManager;
    protected List<T> mAllFiles = null;
    protected List<T> mFiles = null;
    // Keep track if we are currently loading a directory, in case it takes a long time
    protected boolean isLoading = false;

    private HashMap<String, Integer> mFolderOffsets;
    private HashMap<String, String> mLastFocusedItemMap;
    private String mLastLoadedPath = null;
    private final SparseArray<Drawable.ConstantState> mIconStateCache = new SparseArray<>(4);

    /**
     * Mandatory empty constructor for the fragment manager to instantiate the
     * fragment (e.g. after configuration changes).
     */
    @SuppressWarnings("deprecation")
    public AbstractFilePickerFragment() {
        setRetainInstance(false);
    }

    @Override
    public void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null && mCurrentPath == null) {
            String savedPath = savedInstanceState.getString(STATE_CURRENT_PATH);
            if (savedPath != null) {
                mCurrentPath = pathFromString(savedPath);
            }
        }
    }

    @Override
    public void onSaveInstanceState(@NonNull Bundle outState) {
        super.onSaveInstanceState(outState);
        if (mCurrentPath != null) {
            outState.putString(STATE_CURRENT_PATH, pathToString(mCurrentPath));
        }
    }

    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, ViewGroup container,
                             Bundle savedInstanceState) {
        final View view = inflateRootView(inflater, container);

        mFolderOffsets = new HashMap<>();
        mLastFocusedItemMap = new HashMap<>();
        mLastLoadedPath = null;

        recyclerView = (RecyclerView) view.findViewById(android.R.id.list);
        // nnf_fragment_filepicker uses match_parent in both axes, independent of row content.
        // Lint's wrap_content finding does not apply to this layout's android.R.id.list.
        //noinspection InvalidSetHasFixedSize
        recyclerView.setHasFixedSize(true);
        // use a weighted linear layout manager for smooth TV D-pad scrolling
        layoutManager = new app.mpvnova.player.TvWeightedLinearLayoutManager(requireContext());
        layoutManager.setInitialPrefetchItemCount(12);
        recyclerView.setLayoutManager(layoutManager);
        // Directory swaps should feel immediate on TV. Default item animations
        // make focus and scrollbar range briefly track transient old/new rows.
        recyclerView.setItemAnimator(null);
        recyclerView.setItemViewCacheSize(20);
        // Set Item Decoration if exists
        configureItemDecoration(inflater, recyclerView);
        // Set adapter
        mAdapter = new FileItemAdapter<>(this);
        recyclerView.setAdapter(mAdapter);

        onChangePath(mCurrentPath);

        return view;
    }

    @Override
    public void onViewCreated(@NonNull View view, Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);

        // Fall back to root if still null
        if (mCurrentPath == null)
            mCurrentPath = getRoot();
        refresh(mCurrentPath);
    }

    public void clearNavigationHistory() {
        if (mFolderOffsets != null) {
            mFolderOffsets.clear();
        }
        if (mLastFocusedItemMap != null) {
            mLastFocusedItemMap.clear();
        }
        mLastLoadedPath = null;
    }

    @Override
    public void onDestroyView() {
        LoaderManager.getInstance(this).destroyLoader(0);
        if (recyclerView != null) {
            recyclerView.setAdapter(null);
        }
        mAdapter = null;
        recyclerView = null;
        layoutManager = null;
        mAllFiles = null;
        mFiles = null;
        isLoading = false;
        super.onDestroyView();
    }

    protected View inflateRootView(LayoutInflater inflater, ViewGroup container) {
        return inflater.inflate( R.layout.nnf_fragment_filepicker, container, false);
    }

    /**
     * Checks if a divider drawable has been defined in the current theme. If it has, will apply
     * an item decoration with the divider. If no divider has been specified, then does nothing.
     */
    protected void configureItemDecoration(@NonNull LayoutInflater inflater,
                                           @NonNull RecyclerView recyclerView) {
        final TypedArray attributes =
                requireContext().obtainStyledAttributes(new int[]{R.attr.nnf_list_item_divider});
        Drawable divider = attributes.getDrawable(0);
        attributes.recycle();

        if (divider != null) {
            recyclerView.addItemDecoration(new DividerItemDecoration(divider));
        }
    }

    @Override
    public void onAttach(@NonNull Context context) {
        super.onAttach(context);
        Fragment parent = getParentFragment();
        if (parent instanceof OnFilePickedListener) {
            mListener = (OnFilePickedListener) parent;
        } else if (context instanceof OnFilePickedListener) {
            mListener = (OnFilePickedListener) context;
        } else if (getActivity() instanceof OnFilePickedListener) {
            mListener = (OnFilePickedListener) getActivity();
        } else {
            mListener = null;
        }
    }

    @Override
    public void onDetach() {
        super.onDetach();
        mListener = null;
    }

    /**
     * Refreshes the list. Call this when current path changes. This method also checks
     * if permissions are granted and requests them if necessary. See hasPermission()
     * and handlePermission(). By default, these methods do nothing. Override them if
     * you need to request permissions at runtime.
     *
     * @param nextPath path to list files for
     */
    protected void refresh(T nextPath) {
        if (nextPath == null)
            return;
        mCurrentPath = nextPath;
        // Skip loading anything if not initialized yet
        if (getContext() == null || mAdapter == null)
            return;
        isLoading = true;
        if (hasPermission(nextPath)) {
            LoaderManager.getInstance(this)
                    .restartLoader(0, null, AbstractFilePickerFragment.this);
        } else {
            handlePermission(nextPath);
        }
    }

    /**
     * If permission has not been granted yet, this method should request it.
     * <p/>
     * Override only if you need to request a permission.
     *
     * @param path The path for which permission should be requested
     */
    protected void handlePermission(@NonNull T path) {
        // Nothing to do by default
    }

    /**
     * If your implementation needs to request a specific permission to function, check if it
     * has been granted here. You should probably also override handlePermission() to request it.
     *
     * @param path the path for which permissions should be checked
     * @return true if permission has been granted, false otherwise.
     */
    protected boolean hasPermission(@NonNull T path) {
        // Nothing to request by default
        return true;
    }

    /**
     * Instantiate and return a new Loader for the given ID.
     *
     * @param id   The ID whose loader is to be created.
     * @param args Any arguments supplied by the caller.
     * @return Return a new Loader instance that is ready to start loading.
     */
    @NonNull
    @Override
    public Loader<List<T>> onCreateLoader(final int id, final Bundle args) {
        return getLoader();
    }

    @Nullable
    protected List<T> applyClientFilter(@Nullable List<T> data) {
        return data;
    }

    protected void reapplyClientFilter() {
        if (mAdapter == null || layoutManager == null || mAllFiles == null) {
            return;
        }
        final boolean hadRecyclerFocus = recyclerView != null && recyclerView.hasFocus();
        if (hadRecyclerFocus) {
            recyclerView.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
            recyclerView.setFocusable(true);
            recyclerView.requestFocus();
        }
        final List<T> filtered = applyClientFilter(mAllFiles);
        mFiles = filtered;
        mAdapter.setList(filtered);
        layoutManager.scrollToPositionWithOffset(0, 0);
        if (recyclerView != null) {
            final RecyclerView rv = recyclerView;
            final int itemCount = mAdapter.getItemCount();
            final int targetFocusPos = itemCount > 1 ? 1 : (itemCount > 0 ? 0 : RecyclerView.NO_POSITION);
            rv.post(() -> {
                if (rv != recyclerView || !isAdded()) {
                    return;
                }
                if (hadRecyclerFocus) {
                    rv.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
                    if (targetFocusPos != RecyclerView.NO_POSITION) {
                        RecyclerView.ViewHolder vh = rv.findViewHolderForAdapterPosition(targetFocusPos);
                        if (vh != null) {
                            vh.itemView.requestFocus();
                        }
                    }
                    rv.setFocusable(false);
                }
                if (rv instanceof TvNativeScrollbarRecyclerView) {
                    ((TvNativeScrollbarRecyclerView) rv).revealNativeScrollbar();
                }
            });
        }
    }

    /**
     * Called when a previously created loader has finished its load.
     *
     * @param loader The Loader that has finished.
     * @param data   The data generated by the Loader.
     */
    @Override
    public void onLoadFinished(@NonNull final Loader<List<T>> loader,
                               final List<T> data) {
        isLoading = false;
        mAllFiles = data;
        final List<T> filtered = applyClientFilter(data);
        mFiles = filtered;
        if (mAdapter == null || layoutManager == null)
            return;

        final String key = mCurrentPath != null ? pathToString(mCurrentPath) : null;
        final boolean sameDir = key != null && key.equals(mLastLoadedPath);
        final boolean hadRecyclerFocus = recyclerView != null && recyclerView.hasFocus();
        final int prevFirstVisible = sameDir ? layoutManager.findFirstVisibleItemPosition() : 0;
        final View firstRow = sameDir && prevFirstVisible >= 0 ? layoutManager.findViewByPosition(prevFirstVisible) : null;
        final int prevOffset = firstRow != null ? rowOffset(firstRow) : 0;
        final int prevFocusedPos;
        if (sameDir && hadRecyclerFocus) {
            View focusedChild = recyclerView.getFocusedChild();
            prevFocusedPos = focusedChild != null
                    ? recyclerView.getChildAdapterPosition(focusedChild)
                    : RecyclerView.NO_POSITION;
        } else {
            prevFocusedPos = RecyclerView.NO_POSITION;
        }

        // Park focus invisibly on the RecyclerView itself before mutating the adapter so
        // detaching/removing the previously focused row cannot bounce focus to header chips.
        if (hadRecyclerFocus) {
            recyclerView.setDescendantFocusability(ViewGroup.FOCUS_BEFORE_DESCENDANTS);
            recyclerView.setFocusable(true);
            recyclerView.requestFocus();
        }

        mAdapter.setList(filtered);
        onChangePath(mCurrentPath);
        mLastLoadedPath = key;

        final int itemCount = mAdapter.getItemCount();
        final int targetFocusPos;
        if (sameDir) {
            if (prevFirstVisible >= 0 && prevFirstVisible < itemCount) {
                layoutManager.scrollToPositionWithOffset(prevFirstVisible, prevOffset);
            }
            if (prevFocusedPos != RecyclerView.NO_POSITION && itemCount > 0) {
                targetFocusPos = Math.min(prevFocusedPos, itemCount - 1);
            } else {
                targetFocusPos = RecyclerView.NO_POSITION;
            }
        } else {
            String rememberedItem = (key != null && mLastFocusedItemMap != null)
                    ? mLastFocusedItemMap.remove(key)
                    : null;
            int matchedPos = RecyclerView.NO_POSITION;
            if (rememberedItem != null && filtered != null) {
                for (int i = 0; i < filtered.size(); i++) {
                    if (rememberedItem.equals(pathToString(filtered.get(i)))) {
                        matchedPos = i + 1; // +1 for ".." header
                        break;
                    }
                }
            }
            Integer offset = key != null && mFolderOffsets != null ? mFolderOffsets.remove(key) : null;
            if (matchedPos != RecyclerView.NO_POSITION && offset != null) {
                layoutManager.scrollToPositionWithOffset(matchedPos, offset);
            } else {
                layoutManager.scrollToPositionWithOffset(0, 0);
            }
            if (matchedPos != RecyclerView.NO_POSITION) {
                targetFocusPos = matchedPos;
            } else if (itemCount > 1) {
                targetFocusPos = 1;
            } else if (itemCount > 0) {
                targetFocusPos = 0;
            } else {
                targetFocusPos = RecyclerView.NO_POSITION;
            }
        }

        if (recyclerView != null) {
            final RecyclerView rv = recyclerView;
            OneShotPreDrawListener.add(rv, () -> {
                if (rv != recyclerView || !isAdded()) {
                    return;
                }
                if (hadRecyclerFocus) {
                    if (targetFocusPos != RecyclerView.NO_POSITION) {
                        RecyclerView.ViewHolder vh = rv.findViewHolderForAdapterPosition(targetFocusPos);
                        if (vh != null) {
                            rv.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
                            vh.itemView.requestFocus();
                            rv.setFocusable(false);
                        } else {
                            rv.scrollToPosition(targetFocusPos);
                            rv.post(() -> {
                                if (rv != recyclerView || !isAdded()) return;
                                rv.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
                                RecyclerView.ViewHolder vh2 = rv.findViewHolderForAdapterPosition(targetFocusPos);
                                if (vh2 != null) {
                                    vh2.itemView.requestFocus();
                                }
                                rv.setFocusable(false);
                            });
                        }
                    } else {
                        rv.setDescendantFocusability(ViewGroup.FOCUS_AFTER_DESCENDANTS);
                        rv.setFocusable(false);
                    }
                }
                if (rv instanceof TvNativeScrollbarRecyclerView) {
                    ((TvNativeScrollbarRecyclerView) rv).revealNativeScrollbar();
                }
            });
        }
    }

    /**
     * Called when a previously created loader is being reset, and thus
     * making its data unavailable.  The application should at this point
     * remove any references it has to the Loader's data.
     *
     * @param loader The Loader that is being reset.
     */
    @Override
    public void onLoaderReset(@NonNull final Loader<List<T>> loader) {
        isLoading = false;
    }

    /**
     * @param position 0 - n, where the header has been subtracted
     * @param data     the actual file or directory
     * @return an integer greater than 0
     */
    @Override
    public int getItemViewType(int position, @NonNull T data) {
        if (!isDir(data)) {
            return LogicHandler.VIEWTYPE_FILE;
        } else {
            return LogicHandler.VIEWTYPE_DIR;
        }
    }

    @Override
    public void onBindHeaderViewHolder(@NonNull HeaderViewHolder viewHolder) {
        if (!android.text.TextUtils.equals(viewHolder.text.getText(), "..")) {
            viewHolder.text.setText("..");
        }
    }

    /**
     * @param parent   Containing view
     * @param viewType which the ViewHolder will contain
     * @return a view holder for a file or directory
     */
    @NonNull
    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
        final LayoutInflater inflater = LayoutInflater.from(parent.getContext());
        View v;
        switch (viewType) {
            case LogicHandler.VIEWTYPE_HEADER:
                v = inflater.inflate(R.layout.nnf_filepicker_listitem_dir,
                        parent, false);
                return new HeaderViewHolder(v);
            case LogicHandler.VIEWTYPE_FILE:
                v = inflater.inflate(R.layout.nnf_filepicker_listitem_checkable,
                        parent, false);
                return new FileViewHolder(v);
            case LogicHandler.VIEWTYPE_DIR:
            default:
                v = inflater.inflate(R.layout.nnf_filepicker_listitem_dir,
                        parent, false);
                return new DirViewHolder(v);
        }
    }

    /**
     * @param vh       to bind data from either a file or directory
     * @param position 0 - n, where the header has been subtracted
     * @param data     the file or directory which this item represents
     */
    @Override
    public void onBindViewHolder(@NonNull DirViewHolder vh, int position, @NonNull T data) {
        vh.file = data;
        final int iconRes = getIconResource(data);
        final Object boundRes = vh.icon.getTag(R.id.file_picker_icon_res);
        if (!(boundRes instanceof Integer) || ((Integer) boundRes) != iconRes) {
            Drawable cachedIcon = resolveCachedIcon(vh.icon.getContext(), iconRes);
            if (cachedIcon != null) {
                vh.icon.setImageDrawable(cachedIcon);
            } else {
                vh.icon.setImageResource(iconRes);
            }
            vh.icon.setTag(R.id.file_picker_icon_res, iconRes);
        }
        if (vh.icon.getVisibility() != View.VISIBLE) {
            vh.icon.setVisibility(View.VISIBLE);
        }
        final String name = getName(data);
        if (!android.text.TextUtils.equals(vh.text.getText(), name)) {
            vh.text.setText(name);
        }
    }

    protected int getIconResource(@NonNull T data) {
        return isDir(data) ? R.drawable.ic_folder_white_48dp : R.drawable.ic_file_open_48dp;
    }

    @Nullable
    private Drawable resolveCachedIcon(@NonNull Context context, int iconRes) {
        Drawable.ConstantState state = mIconStateCache.get(iconRes);
        if (state != null) {
            return state.newDrawable(context.getResources(), context.getTheme());
        }
        Drawable loaded = AppCompatResources.getDrawable(context, iconRes);
        if (loaded != null && loaded.getConstantState() != null) {
            mIconStateCache.put(iconRes, loaded.getConstantState());
        }
        return loaded;
    }


    /**
     * Called when a header item ("..") is clicked.
     *
     * @param view       that was clicked. Not used in default implementation.
     * @param viewHolder for the clicked view
     */
    public void onClickHeader(@NonNull View view, @NonNull HeaderViewHolder viewHolder) {
        goUp();
    }

    /**
     * Returns the directory currently being viewed.
     */
    public T getCurrentDir() {
        return mCurrentPath;
    }

    /**
     * Browses to the parent directory from the current directory. For example, if the current
     * directory is /foo/bar/, then goUp() will change the current directory to /foo/. It is up to
     * the caller to not call this in vain, e.g. if you are already at the root.
     * <p/>
     */
    public void goUp() {
        if (mCurrentPath == null) {
            return;
        }
        T parent = getParent(mCurrentPath);
        if (parent == null || pathToString(parent).equals(pathToString(mCurrentPath))) {
            return;
        }
        String key = pathToString(mCurrentPath);
        if (mFolderOffsets != null) {
            mFolderOffsets.remove(key);
        }
        if (mLastFocusedItemMap != null) {
            mLastFocusedItemMap.remove(key);
        }
        goToDir(parent, true);
    }

    /**
     * Called when a non-selectable item, typically a directory, is clicked.
     *
     * @param view       that was clicked. Not used in default implementation.
     * @param viewHolder for the clicked view
     */
    public void onClickDir(@NonNull View view, @NonNull DirViewHolder viewHolder) {
        if (viewHolder.file != null && isDir(viewHolder.file)) {
            if (mCurrentPath != null) {
                String key = pathToString(mCurrentPath);
                if (layoutManager != null && mFolderOffsets != null) {
                    mFolderOffsets.put(key, rowOffset(viewHolder.itemView));
                }
                if (mLastFocusedItemMap != null) {
                    mLastFocusedItemMap.put(key, pathToString(viewHolder.file));
                }
            }
            goToDir(viewHolder.file, true);
        }
    }

    private int rowOffset(View row) {
        RecyclerView.LayoutParams params = (RecyclerView.LayoutParams) row.getLayoutParams();
        return layoutManager.getDecoratedTop(row) - params.topMargin - layoutManager.getPaddingTop();
    }

    /**
     * Browses to the designated directory. It is up to the caller verify that the argument is
     * in fact a directory.
     *
     * @param file representing the target directory.
     */
    public void goToDir(@NonNull T file) {
        goToDir(file, true);
    }

    protected void goToDir(@NonNull T file, boolean force) {
        if (!isLoading || force)
            refresh(file);
    }

    /**
     * Case-insensitive natural-order comparison: runs of ASCII digits compare by numeric value,
     * everything else compares like {@link String#compareToIgnoreCase}. O(n).
     */
    public static int naturalCompare(@NonNull CharSequence a, @NonNull CharSequence b) {
        final int na = a.length(), nb = b.length();
        int ia = 0, ib = 0;
        // Lowest-priority tie-breakers; only consulted if the strings are otherwise equal.
        int zeros = 0; // Different amount of leading zeros
        int cases = 0; // Different letter case
        while (ia < na && ib < nb) {
            final char ca = a.charAt(ia), cb = b.charAt(ib);
            final boolean da = ca >= '0' && ca <= '9';
            if (ca == cb && !da) { // Identical chars
                ia++;
                ib++;
                continue;
            }
            if (da && cb >= '0' && cb <= '9') {
                // Both at the start of a number. Skip leading zeros...
                int pa = ia, pb = ib;
                while (pa < na && a.charAt(pa) == '0') pa++;
                while (pb < nb && b.charAt(pb) == '0') pb++;
                // ...then walk both numbers in lockstep: the longer one is larger,
                // otherwise the first differing digit decides.
                int bias = 0;
                for (;; pa++, pb++) {
                    final char x = pa < na ? a.charAt(pa) : '\0';
                    final char y = pb < nb ? b.charAt(pb) : '\0';
                    final boolean mx = x >= '0' && x <= '9';
                    final boolean my = y >= '0' && y <= '9';
                    if (!mx || !my) {
                        if (mx) return 1;
                        if (my) return -1;
                        break;
                    }
                    if (bias == 0)
                        bias = x - y;
                }
                if (bias != 0)
                    return bias;
                if (zeros == 0)
                    zeros = (pa - ia) - (pb - ib);
                ia = pa;
                ib = pb;
                continue;
            }
            // Different chars (at most one is a digit): same folding as String.compareToIgnoreCase()
            final char ua = Character.toUpperCase(ca), ub = Character.toUpperCase(cb);
            if (ua != ub) {
                final char la = Character.toLowerCase(ua), lb = Character.toLowerCase(ub);
                if (la != lb)
                    return la - lb;
            }
            if (cases == 0)
                cases = ca - cb;
            ia++;
            ib++;
        }
        if (ia < na) return 1;
        if (ib < nb) return -1;
        return zeros != 0 ? zeros : cases;
    }

    /**
     * Called when a selectable item is clicked. The item will be a file.
     *
     * @param view       that was clicked. Not used in default implementation.
     * @param viewHolder for the clicked view
     */
    public void onClickCheckable(@NonNull View view, @NonNull FileViewHolder viewHolder) {

    }

    /**
     * Called when a selectable item is long clicked. The item will be a directory.
     *
     * @param view       that was clicked. Not used in default implementation.
     * @param viewHolder for the clicked view
     * @return true if the callback consumed the long click, false otherwise.
     */
    public boolean onLongClickCheckable(@NonNull View view, @NonNull DirViewHolder viewHolder) {
        return false;
    }

    public boolean onLongClickFile(@NonNull View view, @NonNull FileViewHolder viewHolder) {
        return false;
    }

    public void onChangePath(T file) {
        // No default implementation
    }

    /**
     * This interface must be implemented by activities that contain this
     * fragment to allow an interaction in this fragment to be communicated
     * to the activity and potentially other fragments contained in that
     * activity.
     * <p/>
     * See the Android Training lesson <a href=
     * "http://developer.android.com/training/basics/fragments/communicating
     * .html"
     * >Communicating with Other Fragments</a> for more information.
     */
    // FIXME: this interface is terrible
    public interface OnFilePickedListener {
        void onFilePicked(@NonNull File file);
        void onDirPicked(@NonNull File dir);

        void onCancelled();
    }

    public class HeaderViewHolder extends RecyclerView.ViewHolder implements View.OnClickListener {
        final TextView text;

        public HeaderViewHolder(View v) {
            super(v);
            v.setOnClickListener(this);
            text = (TextView) v.findViewById(android.R.id.text1);
        }

        /**
         * Called when a view has been clicked.
         *
         * @param v The view that was clicked.
         */
        @Override
        public void onClick(View v) {
            onClickHeader(v, this);
        }
    }

    public class DirViewHolder extends RecyclerView.ViewHolder implements View.OnClickListener, View.OnLongClickListener {

        public final ImageView icon;
        public final TextView text;
        @Nullable
        public final ProgressBar watchProgress;
        @Nullable
        public final View watchedBadge;
        public T file;

        public DirViewHolder(View v) {
            super(v);
            v.setOnClickListener(this);
            v.setOnLongClickListener(this);
            icon = (ImageView) v.findViewById(R.id.item_icon);
            text = (TextView) v.findViewById(android.R.id.text1);
            watchProgress = v.findViewById(R.id.item_watch_progress);
            watchedBadge = v.findViewById(R.id.item_watched_badge);
        }

        /**
         * Called when a view has been clicked.
         *
         * @param v The view that was clicked.
         */
        @Override
        public void onClick(View v) {
            onClickDir(v, this);
        }

        /**
         * Called when a view has been long clicked.
         *
         * @param v The view that was clicked.
         */
        @Override
        public boolean onLongClick(View v) { return onLongClickCheckable(v, this); }
    }

    public class FileViewHolder extends DirViewHolder {

        public FileViewHolder(View v) {
            super(v);
        }

        /**
         * Called when a view has been clicked.
         *
         * @param v The view that was clicked.
         */
        @Override
        public void onClick(View v) {
            onClickCheckable(v, this);
        }

        /**
         * Called when a view has been long clicked.
         *
         * @param v The view that was clicked.
         */
        @Override
        public boolean onLongClick(View v) { return onLongClickFile(v, this); }
    }

}
