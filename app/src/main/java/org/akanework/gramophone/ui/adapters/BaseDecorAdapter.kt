/*
 *     Copyright (C) 2024 Akane Foundation
 *
 *     Gramophone is free software: you can redistribute it and/or modify
 *     it under the terms of the GNU General Public License as published by
 *     the Free Software Foundation, either version 3 of the License, or
 *     (at your option) any later version.
 *
 *     Gramophone is distributed in the hope that it will be useful,
 *     but WITHOUT ANY WARRANTY; without even the implied warranty of
 *     MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 *     GNU General Public License for more details.
 *
 *     You should have received a copy of the GNU General Public License
 *     along with this program.  If not, see <https://www.gnu.org/licenses/>.
 */

package org.akanework.gramophone.ui.adapters

import android.content.Context
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.appcompat.widget.PopupMenu
import androidx.core.content.edit
import androidx.core.content.pm.ShortcutManagerCompat
import androidx.media3.common.Player.REPEAT_MODE_OFF
import androidx.preference.PreferenceManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.ImageButton
import androidx.core.view.updateLayoutParams
import androidx.core.widget.doAfterTextChanged
import kotlinx.coroutines.flow.MutableStateFlow
import org.akanework.gramophone.logic.dpToPx
import org.akanework.gramophone.R
import org.akanework.gramophone.logic.KCustomOrder
import org.akanework.gramophone.logic.ui.ItemHeightHelper
import org.akanework.gramophone.logic.ui.MyRecyclerView
import org.akanework.gramophone.logic.ui.QuickLinearSmoothScroller
import org.akanework.gramophone.logic.setMediaItemsWithTitle
import org.akanework.gramophone.ui.fragments.AdapterFragment
import org.akanework.gramophone.ui.getAdapterType

open class BaseDecorAdapter<T : AdapterFragment.BaseInterface<*>>(
    protected val adapter: T,
    private val pluralStr: Int
) : MyRecyclerView.Adapter<BaseDecorAdapter.ViewHolder>(), ItemHeightHelper {

    protected val context: Context = adapter.context
    private val dpHeight = context.resources.getDimensionPixelSize(R.dimen.decor_height)
    private var recyclerView: MyRecyclerView? = null
    private var prefs = PreferenceManager.getDefaultSharedPreferences(context.applicationContext)
    var jumpUpPos: (() -> Int)? = null
    var jumpDownPos: (() -> Int)? = null
    var offsetPos: (() -> Int)? = null

    // Gramophone K: hide this row completely (e.g. "0 folders" row in folder tabs)
    var kHidden = false
    // Gramophone K: search box in this row; kOnlySearch hides counter and buttons
    var kSearchQuery: MutableStateFlow<String>? = null
    var kOnlySearch = false

    override fun onCreateViewHolder(
        parent: ViewGroup,
        viewType: Int,
    ): ViewHolder {
        val view = adapter.layoutInflater.inflate(R.layout.general_decor, parent, false)
        val holder = ViewHolder(view)
        holder.kSearchText.doAfterTextChanged {
            val s = it?.toString() ?: ""
            holder.kSearchClear.visibility = if (s.isEmpty()) View.GONE else View.VISIBLE
            if (!holder.kBinding) holder.kQuery?.value = s
        }
        holder.kSearchText.setOnEditorActionListener { v, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                v.context.getSystemService(InputMethodManager::class.java)
                    ?.hideSoftInputFromWindow(v.windowToken, 0)
                v.clearFocus()
                true
            } else false
        }
        holder.kSearchClear.setOnClickListener { holder.kSearchText.setText("") }
        return holder
    }

    // Gramophone K: view holders are shared between lists, so (re)bind the search target here
    private fun bindSearch(holder: ViewHolder) {
        val q = kSearchQuery
        holder.kQuery = q
        holder.kSearchBox.visibility = if (q != null) View.VISIBLE else View.INVISIBLE
        val text = q?.value ?: ""
        if (holder.kSearchText.text.toString() != text) {
            holder.kBinding = true
            holder.kSearchText.setText(text)
            holder.kBinding = false
        }
        holder.counter.visibility = if (kOnlySearch) View.GONE else View.VISIBLE
        holder.kSearchBox.updateLayoutParams<ViewGroup.MarginLayoutParams> {
            marginStart = if (kOnlySearch) 20.dpToPx(context) else 16.dpToPx(context)
        }
        if (kOnlySearch) {
            holder.sortButton.visibility = View.GONE
            holder.playAll.visibility = View.GONE
            holder.shuffleAll.visibility = View.GONE
        }
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        holder.itemView.visibility = if (kHidden) View.GONE else View.VISIBLE
        holder.itemView.layoutParams = holder.itemView.layoutParams.apply {
            height = if (kHidden) 0 else dpHeight
        }
        val count = adapter.itemCountForDecor
        holder.playAll.visibility =
            if (adapter is SongAdapter && adapter.isSubFragment != R.id.songs ||
                adapter is AlbumAdapter) View.VISIBLE else View.GONE
        holder.shuffleAll.visibility =
            if (adapter is SongAdapter && adapter.isSubFragment != R.id.songs ||
                adapter is AlbumAdapter) View.VISIBLE else View.GONE
        holder.counter.text = context.resources.getQuantityString(pluralStr, count, count)
        if (adapter is SongAdapter) {
            holder.counter.setOnClickListener {
                goToPlayingSong()
            }
        }
        holder.sortButton.visibility =
            if (adapter.sortType.value != Sorter.Type.None || adapter.canChangeLayout) View.VISIBLE else View.GONE
        holder.sortButton.setOnClickListener { view ->
            val popupMenu = PopupMenu(context, view)
            popupMenu.inflate(R.menu.sort_menu)
            val buttonMap = mapOf(
                Pair(R.id.natural, Sorter.Type.NaturalOrder),
                Pair(R.id.name, Sorter.Type.ByTitleAscending),
                Pair(R.id.artist, Sorter.Type.ByArtistAscending),
                Pair(R.id.artist_year, Sorter.Type.ByArtistYearAscending),
                Pair(R.id.album, Sorter.Type.ByAlbumTitleAscending),
                Pair(R.id.album_artist, Sorter.Type.ByAlbumArtistAscending),
                Pair(R.id.album_artist_year, Sorter.Type.ByAlbumArtistYearAscending),
                Pair(R.id.album_year, Sorter.Type.ByAlbumYearDescending),
                Pair(R.id.size, Sorter.Type.BySizeDescending),
                Pair(R.id.k_album_count, Sorter.Type.ByAlbumSizeDescending),
                Pair(R.id.add_date, Sorter.Type.ByAddDateDescending),
                Pair(R.id.release_date, Sorter.Type.ByReleaseDateDescending),
                Pair(R.id.mod_date, Sorter.Type.ByModifiedDateDescending),
                Pair(R.id.file_path, Sorter.Type.ByFilePathAscending)
            )
            val layoutMap = mapOf(
                Pair(R.id.list, BaseAdapter.LayoutType.LIST),
                Pair(R.id.compact_list, BaseAdapter.LayoutType.COMPACT_LIST),
                Pair(R.id.grid, BaseAdapter.LayoutType.GRID),
                Pair(R.id.compact_grid, BaseAdapter.LayoutType.COMPACT_GRID)
            )
            buttonMap.forEach {
                popupMenu.menu.findItem(it.key).isVisible = adapter.sortTypes.contains(it.value)
            }
            layoutMap.forEach {
                popupMenu.menu.findItem(it.key).isVisible = adapter.canChangeLayout
            }
            popupMenu.menu.findItem(R.id.display).isVisible = adapter.canChangeLayout
            // Gramophone K: user defined order for folder / artist song lists
            val kSongAdapter = (adapter as? SongAdapter)?.takeIf { it.kOrderKey != null }
            val kKey = kSongAdapter?.let { it.kOrderKey!!.invoke(it.getSongList()) }
            if (kSongAdapter != null) {
                popupMenu.menu.findItem(R.id.natural).setTitle(R.string.k_custom_order)
                if (kKey != null && KCustomOrder.has(context, kKey))
                    popupMenu.menu.add(Menu.NONE, R.id.k_reset_order, 101, R.string.k_reset_order)
            }
            val currentSort = adapter.sortType.value
            val activeEntry = if (currentSort != Sorter.Type.None) {
                buttonMap.entries.find {
                    it.value == currentSort || Sorter.Type.inverse(it.value) == currentSort
                } ?: throw IllegalStateException("Invalid sortType ${currentSort.name}")
            } else null
            if (activeEntry != null) {
                popupMenu.menu.findItem(activeEntry.key).isChecked = true
            }
            if (adapter.canChangeLayout) {
                when (adapter.layoutType) {
                    in layoutMap.values -> {
                        popupMenu.menu.findItem(
                            layoutMap.entries
                                .first { it.value == adapter.layoutType }.key
                        ).isChecked = true
                    }

                    else -> throw IllegalStateException("Invalid layoutType ${adapter.layoutType?.name}")
                }
            }
            val reverseItem = popupMenu.menu.findItem(R.id.reverse_order)
            val inverse = Sorter.Type.inverse(currentSort)
            if (activeEntry == null || inverse == null) {
                reverseItem.isVisible = false
            } else {
                reverseItem.isChecked = currentSort != activeEntry.value
            }
            popupMenu.setOnMenuItemClickListener { menuItem ->
                when (menuItem.itemId) {
                    in buttonMap.keys -> {
                        if (!menuItem.isChecked) {
                            val baseType = buttonMap[menuItem.itemId]!!
                            val reverse = prefs.getBoolean("S" + getAdapterType(adapter) +
                                    "_reverse_" + baseType, false)
                            val targetType = if (!reverse) baseType else
                                Sorter.Type.inverse(baseType) ?: baseType
                            reverseItem.isChecked = reverse
                            adapter.sort(targetType)
                            menuItem.isChecked = true
                            prefs.edit {
                                putString(
                                    "S" + getAdapterType(adapter).toString(),
                                    targetType.toString()
                                )
                            }
                        }
                        true
                    }

                    in layoutMap.keys -> {
                        if (!menuItem.isChecked) {
                            adapter.layoutType = layoutMap[menuItem.itemId]!!
                            menuItem.isChecked = true
                            prefs.edit {
                                putString(
                                    "L" + getAdapterType(adapter).toString(),
                                    layoutMap[menuItem.itemId].toString()
                                )
                            }
                        }
                        true
                    }

                    R.id.reverse_order -> {
                        menuItem.isChecked = !menuItem.isChecked
                        val activeId = buttonMap.entries.first {
                            it.value == adapter.sortType.value || Sorter.Type.inverse(it.value) == adapter.sortType.value
                        }.key
                        val baseType = buttonMap[activeId]!!
                        val targetType = if (menuItem.isChecked) Sorter.Type.inverse(baseType) ?: baseType else baseType
                        adapter.sort(targetType)
                        prefs.edit {
                            putBoolean("S" + getAdapterType(adapter) + "_reverse_" + baseType,
                                menuItem.isChecked)
                            putString(
                                "S" + getAdapterType(adapter).toString(),
                                targetType.toString()
                            )
                        }
                        true
                    }

                    R.id.k_reset_order -> {
                        KCustomOrder.reset(context, kKey!!)
                        true
                    }

                    else -> onExtraMenuButtonPressed(menuItem)
                }
            }
            onSortButtonPressed(popupMenu)
            popupMenu.show()
        }
        holder.playAll.setOnClickListener {
            if (adapter is SongAdapter) {
                val controller = adapter.getActivity().getPlayer()
                val songList = adapter.getSongList()
                controller?.apply {
                    setMediaItemsWithTitle(
                        songList,
                        title = runBlocking { adapter.queueTitle!!.first() },
                        shuffleEnabled = false,
                        repeatMode = REPEAT_MODE_OFF,
                    )
                    if (songList.isNotEmpty()) {
                        prepare()
                        play()
                    }
                }
            } else if (adapter is AlbumAdapter) {
                val list = adapter.getAlbumList()
                val controller = adapter.getActivity().getPlayer()
                controller?.apply {
                    list.takeIf { it.isNotEmpty() }?.also { albums ->
                        setMediaItemsWithTitle(
                            albums.flatMap { it.songList },
                            title = runBlocking { adapter.queueTitle.first() },
                            shuffleEnabled = false,
                            repeatMode = REPEAT_MODE_OFF,
                        )
                        prepare()
                        play()
                    } ?: setMediaItems(listOf())
                }
            }
        }
        holder.shuffleAll.setOnClickListener {
            ShortcutManagerCompat.reportShortcutUsed(context, "shuffle_all")
            if (adapter is SongAdapter) {
                val songList = adapter.getSongList()
                val controller = adapter.getActivity().getPlayer()
                controller?.apply {
                    setMediaItemsWithTitle(
                        songList,
                        title = runBlocking { adapter.queueTitle!!.first() },
                        shuffleEnabled = true,
                    )
                    if (songList.isNotEmpty()) {
                        prepare()
                        play()
                    }
                }
            } else if (adapter is AlbumAdapter) {
                val list = adapter.getAlbumList()
                val controller = adapter.getActivity().getPlayer()
                controller?.apply {
                    list.takeIf { it.isNotEmpty() }?.also { albums ->
                        setMediaItemsWithTitle(
                            albums.shuffled().flatMap { it.songList },
                            title = context.getString(R.string.shuffled,
                                    runBlocking { adapter.queueTitle.first() }),
                            shuffleEnabled = false,
                            repeatMode = REPEAT_MODE_OFF,
                        )
                        prepare()
                        play()
                    } ?: setMediaItems(listOf())
                }
            }
        }
        // Gramophone K: jump up/down buttons are hidden
        holder.jumpUp.visibility = View.GONE
        holder.jumpDown.visibility = View.GONE
        bindSearch(holder)
    }

    fun goToPlayingSong() {
        if (adapter is SongAdapter) {
            adapter.getPlayingSong()?.let { scrollToViewPosition(
                (offsetPos?.invoke() ?: 0) + itemCount + it) }
        }
    }

    override fun onViewRecycled(holder: ViewHolder) {
        holder.kQuery = null
        holder.sortButton.setOnClickListener(null)
        holder.playAll.setOnClickListener(null)
        holder.shuffleAll.setOnClickListener(null)
        holder.jumpUp.setOnClickListener(null)
        holder.jumpDown.setOnClickListener(null)
        super.onViewRecycled(holder)
    }

    override fun onAttachedToRecyclerView(recyclerView: MyRecyclerView) {
        super.onAttachedToRecyclerView(recyclerView)
        this.recyclerView = recyclerView
    }

    override fun onDetachedFromRecyclerView(recyclerView: MyRecyclerView) {
        super.onDetachedFromRecyclerView(recyclerView)
        this.recyclerView = null
    }

    private fun scrollToViewPosition(pos: Int) {
        val smoothScroller = object : QuickLinearSmoothScroller(context) {
            override fun calculateDtToFit(
                viewStart: Int,
                viewEnd: Int,
                boxStart: Int,
                boxEnd: Int,
                snapPreference: Int
            ): Int {
                return (super.calculateDtToFit(
                    viewStart,
                    viewEnd,
                    boxStart,
                    boxEnd,
                    snapPreference
                )) + (viewEnd - viewStart) / 2
            }

            override fun getVerticalSnapPreference(): Int {
                return SNAP_TO_START
            }
        }
        smoothScroller.targetPosition = pos
        recyclerView?.startSmoothScrollCompat(smoothScroller)
    }

    protected open fun onSortButtonPressed(popupMenu: PopupMenu) {}
    protected open fun onExtraMenuButtonPressed(menuItem: MenuItem): Boolean = false

    override fun getItemCount(): Int = 1
    override fun getItemViewType(position: Int): Int = R.layout.general_decor

    class ViewHolder(
        view: View,
    ) : RecyclerView.ViewHolder(view) {
        val sortButton: MaterialButton = view.findViewById(R.id.sort)
        val createPlaylist: MaterialButton = view.findViewById(R.id.create_playlist)
        val playAll: MaterialButton = view.findViewById(R.id.play_all)
        val shuffleAll: MaterialButton = view.findViewById(R.id.shuffle_all)
        val jumpUp: MaterialButton = view.findViewById(R.id.jumpUp)
        val jumpDown: MaterialButton = view.findViewById(R.id.jumpDown)
        val counter: TextView = view.findViewById(R.id.song_counter)
        val kSearchBox: View = view.findViewById(R.id.k_search_box)
        val kSearchText: EditText = view.findViewById(R.id.k_search_text)
        val kSearchClear: ImageButton = view.findViewById(R.id.k_search_clear)
        var kQuery: MutableStateFlow<String>? = null
        var kBinding = false
    }

    fun updateSongCounter() {
        // Gramophone K: with a payload the same view holder is rebound (no change animation
        // with a new holder), so a focused search box keeps focus while typing
        notifyItemChanged(0, true)
    }

    override fun getItemHeightFromZeroTo(to: Int): Int {
        return if (to > 0 && !kHidden) dpHeight else 0
    }
}