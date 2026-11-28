package org.openwave.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AbsListView;
import android.widget.BaseAdapter;
import androidx.recyclerview.widget.RecyclerView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final int PICK_M3U = 31;
    private static final String[] PAGES = {"Home", "Search", "Guide", "TV", "Movies", "Series", "Sports", "Favorites", "Downloads", "Playlists", "Settings"};
    private static final int[] ICONS = {R.drawable.ic_home, R.drawable.ic_search, R.drawable.ic_guide, R.drawable.ic_tv, R.drawable.ic_movie, R.drawable.ic_series, R.drawable.ic_sports, R.drawable.ic_star, R.drawable.ic_playlist, R.drawable.ic_settings};
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private Library library;
    private EpgStore epg;
    private FrameLayout pageFrame;
    private TextView pageTitle;
    private TextView pageSubtitle;
    private LinearLayout nav;
    private String page = "Home";
    private String category = "All";
    private long lastLiveRefresh;
    private String searchType = "All";
    private String searchQuery = "";
    private LinearLayout searchChips;
    private String sportsTab = "For you";
    private LinearLayout rightPane;
    private final List<Channel> displayed = new ArrayList<>();
    private ChannelAdapter adapter;
    private BaseAdapter activeAdapter;
    private androidx.recyclerview.widget.RecyclerView.Adapter<?> gridAdapter;

    private void refreshAdapters() {
        if (gridAdapter != null) gridAdapter.notifyDataSetChanged();
        else if (activeAdapter != null) activeAdapter.notifyDataSetChanged();
    }
    private boolean returningFromPlayer;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        ImageLoader.init(this);
        getWindow().setFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN, WindowManager.LayoutParams.FLAG_FULLSCREEN);
        setContentView(loadingScreen());
        io.execute(() -> {
            Library loaded = new Library(this);
            EpgStore guide = new EpgStore(this);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                library = loaded; epg = guide;
                Downloads.start(this);
                buildShell();
                showPage("Home");
                String resumeKey = getIntent().getStringExtra("resumeKey");
                if (resumeKey != null) {
                    Channel found = null;
                    for (Channel c : library.recentChannels()) if (c.key().equals(resumeKey)) { found = c; break; }
                    if (found == null) for (Channel c : library.allChannels()) if (c.key().equals(resumeKey)) { found = c; break; }
                    if (found != null) play(found);
                }
            });
        });
    }

    /** Shown the instant the app opens, while the catalogue loads in the background. */
    private View loadingScreen() {
        FrameLayout f = new FrameLayout(this);
        f.addView(ArtView.variant(this, 0), new FrameLayout.LayoutParams(-1, -1));
        LinearLayout box = Ui.column(this);
        box.setGravity(Gravity.CENTER);
        TextView mark = Ui.text(this, "OPENWAVE", 26, Ui.TEXT);
        Ui.bold(mark); mark.setLetterSpacing(0.3f); mark.setGravity(Gravity.CENTER);
        box.addView(mark, Ui.lp(this, -2, 40, 0));
        android.widget.ProgressBar spin = new android.widget.ProgressBar(this);
        spin.setIndeterminateTintList(android.content.res.ColorStateList.valueOf(Ui.TEXT));
        box.addView(spin, Ui.lp(this, 40, 40, 22));
        TextView note = Ui.text(this, "Loading your library…", 14, Ui.MUTED);
        note.setGravity(Gravity.CENTER);
        box.addView(note, Ui.lp(this, -2, 24, 14));
        f.addView(box, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));
        return f;
    }

    private static final String[] LABELS = {"Home", "Search", "Guide", "Live TV", "Movies", "Series", "Sports", "Favorites", "Downloads", "Playlists", "Settings"};
    private TextView clockView;

    private void buildShell() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Ui.BG);
        LinearLayout right = Ui.column(this);
        rightPane = right;
        root.addView(right, new FrameLayout.LayoutParams(-1, -1));
        pageTitle = Ui.text(this, "", 30, Ui.TEXT); Ui.bold(pageTitle);
        right.addView(pageTitle, Ui.lp(this, -1, 40, 0));
        pageSubtitle = Ui.text(this, "", 13, Ui.MUTED);
        right.addView(pageSubtitle, Ui.lp(this, -1, 24, 0));
        pageFrame = new FrameLayout(this);
        right.addView(pageFrame, new LinearLayout.LayoutParams(-1, 0, 1));

        FrameLayout bar = new FrameLayout(this);
        nav = Ui.row(this);
        nav.setGravity(Gravity.CENTER);
        for (int i = 0; i < PAGES.length; i++) {
            String item = PAGES[i];
            TextView tab = Ui.text(this, LABELS[i], 13, Ui.MUTED);
            tab.setGravity(Gravity.CENTER);
            tab.setPadding(Ui.dp(this, 11), 0, Ui.dp(this, 11), 0);
            tab.setTag(item);
            tab.setFocusable(true); tab.setClickable(true);
            tab.setOnClickListener(v -> showPage(item));
            tab.setOnFocusChangeListener((v, focused) -> {
                styleTab((TextView) v, item.equals(page), focused);
                v.animate().scaleX(focused ? 1.08f : 1f).scaleY(focused ? 1.08f : 1f).setDuration(120).start();
            });
            LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(-2, Ui.dp(this, 32));
            tp.leftMargin = Ui.dp(this, 2); tp.rightMargin = Ui.dp(this, 2);
            nav.addView(tab, tp);
        }
        FrameLayout.LayoutParams np = new FrameLayout.LayoutParams(-2, Ui.dp(this, 34), Gravity.TOP | Gravity.CENTER_HORIZONTAL);
        np.topMargin = Ui.dp(this, 26);
        bar.addView(nav, np);
        clockView = Ui.text(this, "", 14, Ui.TEXT); Ui.bold(clockView);
        FrameLayout.LayoutParams cp = new FrameLayout.LayoutParams(-2, Ui.dp(this, 34), Gravity.TOP | Gravity.END);
        cp.topMargin = Ui.dp(this, 26); cp.rightMargin = Ui.dp(this, 48);
        bar.addView(clockView, cp);
        root.addView(bar, new FrameLayout.LayoutParams(-1, Ui.dp(this, 70), Gravity.TOP));
        setContentView(root);
    }

    private void styleTab(TextView t, boolean selected, boolean focused) {
        t.setBackground(Ui.background(focused ? Ui.TEXT : selected ? Ui.GLASS : android.graphics.Color.TRANSPARENT, Ui.dp(this, 40)));
        t.setTextColor(focused ? Ui.BG : selected ? Ui.TEXT : Ui.MUTED);
        t.setTypeface(Typeface.DEFAULT, selected || focused ? Typeface.BOLD : Typeface.NORMAL);
    }

    private void showPage(String item) {
        if (!item.equals(page)) category = "All";
        page = item;
        pageTitle.setText(item.equals("TV") ? "Live TV" : item);
        boolean showcase = item.equals("Home") || item.equals("Sports");
        if (showcase) rightPane.setPadding(0, 0, 0, 0);
        else rightPane.setPadding(Ui.dp(this, 48), Ui.dp(this, 76), Ui.dp(this, 48), Ui.dp(this, 24));
        pageTitle.setVisibility(showcase ? View.GONE : View.VISIBLE);
        pageSubtitle.setVisibility(showcase ? View.GONE : View.VISIBLE);
        pageFrame.removeAllViews();
        for (int i = 0; i < nav.getChildCount(); i++) {
            View v = nav.getChildAt(i);
            if (v instanceof TextView && v.getTag() instanceof String) styleTab((TextView) v, item.equals(v.getTag()), v.isFocused());
        }
        clockView.setText(new SimpleDateFormat("h:mm a", Locale.getDefault()).format(new Date()));
        ShowcasePages.Actions actions = new ShowcasePages.Actions() {
            public void play(Channel channel) { MainActivity.this.play(channel); }
            public void options(Channel channel) { itemOptions(channel); }
            public void navigate(String target) { showPage(target); }
            public void whichChannel(SportsData.Event event) { MainActivity.this.whichChannel(event); }
            public void sportsTab(String tab) { sportsTab = tab; showPage("Sports"); }
        };
        switch (item) {
            case "Home": pageFrame.addView(ShowcasePages.home(this, library, epg, actions)); break;
            case "Sports": pageFrame.addView(SportsPage.build(this, library, epg, actions, sportsTab)); break;
            case "TV": case "Movies": case "Series": case "Favorites": case "Search": showBrowser(); break;
            case "Guide": showGuide(); break;
            case "Downloads": showDownloads(); break;
            case "Playlists": showPlaylists(); break;
            default: showSettings(); break;
        }
    }

    private void showBrowser() {
        gridAdapter = null;
        LinearLayout body = Ui.column(this);
        pageFrame.addView(body, new FrameLayout.LayoutParams(-1, -1));
        if (library.playlists.isEmpty()) {
            pageSubtitle.setText("Add an M3U or Xtream playlist to begin.");
            TextView empty = Ui.text(this, "Nothing here yet", 24, Ui.TEXT); Ui.bold(empty);
            body.addView(empty, Ui.lp(this, -1, 40, 40));
            body.addView(Ui.text(this, "Add an M3U link or Xtream login to fill your channels, movies and series.", 15, Ui.MUTED), Ui.lp(this, -1, 28, 4));
            Button add = Ui.pill(this, "Add playlist", true);
            add.setOnClickListener(v -> showPage("Playlists"));
            body.addView(add, Ui.lp(this, 190, 46, 18));
            return;
        }
        if (page.equals("TV") || page.equals("Movies") || page.equals("Series")) { showColumns(body); return; }
        pageSubtitle.setText(library.allChannels().size() + " titles · Hold OK for options");
        if (page.equals("Search")) {
            searchType = "All"; searchQuery = "";
            EditText search = Ui.input(this, "Search channels, movies and series");
            body.addView(search, Ui.lp(this, -1, 50, 6));
            // TV pattern: focusing the field never pops the keyboard; OK opens it, Search/Done/Back closes it.
            search.setShowSoftInputOnFocus(false);
            search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI);
            search.setOnClickListener(v -> {
                android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(search, 0);
            });
            search.setOnEditorActionListener((v, action, event) -> {
                android.view.inputmethod.InputMethodManager imm = (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
                if (imm != null) imm.hideSoftInputFromWindow(search.getWindowToken(), 0);
                View next = search.focusSearch(View.FOCUS_DOWN);
                if (next != null) next.requestFocus();
                return true;
            });
            search.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                public void onTextChanged(CharSequence s, int start, int before, int count) { searchQuery = s.toString(); filter(searchQuery); }
                public void afterTextChanged(Editable s) { }
            });
            searchChips = Ui.row(this);
            for (String type : SEARCH_TYPES) {
                Button chip = Ui.chip(this, type, type.equals(searchType));
                chip.setOnClickListener(v -> setSearchType(type));
                LinearLayout.LayoutParams cp = Ui.lp(this, -2, 36, 0); cp.rightMargin = Ui.dp(this, 8);
                searchChips.addView(chip, cp);
            }
            body.addView(searchChips, Ui.lp(this, -1, 44, 8));
        } else {
            HorizontalScrollView categories = new HorizontalScrollView(this);
            categories.setHorizontalScrollBarEnabled(false);
            LinearLayout chips = Ui.row(this);
            categories.addView(chips);
            Set<String> names = new LinkedHashSet<>(); names.add("All");
            for (Channel c : library.allChannels()) {
                if (page.equals("Movies") && c.kind.equals("movie") ||
                        page.equals("Series") && c.kind.equals("series") ||
                        page.equals("TV") && c.kind.equals("live") ||
                        page.equals("Favorites") && library.favorites.contains(c.key())) names.add(c.group);
            }
            for (String name : names) {
                Button chip = Ui.chip(this, name, name.equals(category));
                chip.setOnClickListener(v -> {
                    category = name; filter("");
                    for (int i = 0; i < chips.getChildCount(); i++) Ui.setChipSelected(this, (Button) chips.getChildAt(i), ((Button) chips.getChildAt(i)).getText().toString().equals(name));
                });
                LinearLayout.LayoutParams cp = Ui.lp(this, -2, 36, 0);
                cp.rightMargin = Ui.dp(this, 8);
                chips.addView(chip, cp);
            }
            categories.setClipToPadding(false);
            categories.setPadding(Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4), Ui.dp(this, 4));
            body.addView(categories, Ui.lp(this, -1, 52, 6));
        }
        body.addView(channelList(), new LinearLayout.LayoutParams(-1, 0, 1));
        filter("");
    }

    private RecyclerView posterGrid(int columns, View.OnKeyListener keys) {
        RecyclerView grid = new RecyclerView(this);
        grid.setLayoutManager(new androidx.recyclerview.widget.GridLayoutManager(this, columns));
        grid.setItemAnimator(null);
        grid.setPadding(0, Ui.dp(this, 12), 0, Ui.dp(this, 24));
        grid.setClipToPadding(false);
        grid.setHasFixedSize(true);
        grid.setItemViewCacheSize(14);
        grid.getRecycledViewPool().setMaxRecycledViews(0, 30);
        activeAdapter = null;
        gridAdapter = new RecyclerView.Adapter<PosterHolder>() {
            @Override public int getItemCount() { return displayed.size(); }
            @Override public PosterHolder onCreateViewHolder(ViewGroup parent, int type) {
                PosterHolder holder = new PosterHolder();
                holder.itemView.setOnKeyListener(keys);
                return holder;
            }
            @Override public void onBindViewHolder(PosterHolder holder, int position) { holder.bind(displayed.get(position)); }
        };
        grid.setAdapter(gridAdapter);
        return grid;
    }

    private ListView channelList() {
        ListView list = new ListView(this);
        list.setDividerHeight(Ui.dp(this, 6));
        list.setDivider(null);
        list.setSelector(Ui.selectorRing(this)); list.setDrawSelectorOnTop(true);
        list.setClipToPadding(false);
        list.setPadding(Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 20));
        list.setBackgroundColor(Ui.BG);
        adapter = new ChannelAdapter();
        activeAdapter = adapter;
        list.setAdapter(adapter);
        list.setOnItemClickListener((parent, view, position, id) -> {
            Channel c = displayed.get(position);
            if (c.kind.equals("more")) setSearchType(c.id);
            else if (!isMarker(c)) play(c);
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            if (isMarker(displayed.get(position))) return true;
            itemOptions(displayed.get(position)); return true;
        });
        list.setOnKeyListener((v, code, event) -> {
            if (code == KeyEvent.KEYCODE_MENU && event.getAction() == KeyEvent.ACTION_DOWN) {
                int selected = list.getSelectedItemPosition();
                if (selected >= 0 && selected < displayed.size() && !isMarker(displayed.get(selected))) { itemOptions(displayed.get(selected)); return true; }
            }
            return false;
        });
        return list;
    }

    private void outline(ListView list, boolean focused) {
        list.setSelector(focused ? Ui.selectorRing(this) : new android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT));
    }

    /** Live TV, Movies and Series: categories down the left, the chosen category's titles on the right. */
    private void showColumns(LinearLayout body) {
        String kind = page.equals("Movies") ? "movie" : page.equals("Series") ? "series" : "live";
        String allLabel = kind.equals("movie") ? "All movies" : kind.equals("series") ? "All series" : "All channels";
        String noun = kind.equals("movie") ? "movies" : kind.equals("series") ? "series" : "channels";
        int posterColumns = 4;
        // Grouped once, so moving through categories stays quick with very large playlists.
        Map<String, List<Channel>> groups = new LinkedHashMap<>();
        List<Channel> all = new ArrayList<>();
        groups.put("All", all);
        for (Channel c : library.allChannels()) {
            if (!c.kind.equals(kind)) continue;
            all.add(c);
            if (c.group.equals("All")) continue;
            List<Channel> members = groups.get(c.group);
            if (members == null) groups.put(c.group, members = new ArrayList<>());
            members.add(c);
        }
        List<String> names = new ArrayList<>(groups.keySet());
        if (!groups.containsKey(category)) category = "All";

        LinearLayout columns = Ui.row(this);
        columns.setGravity(Gravity.TOP);
        body.addView(columns, new LinearLayout.LayoutParams(-1, 0, 1));

        ListView side = new ListView(this);
        side.setId(View.generateViewId());
        side.setDivider(null); side.setDividerHeight(Ui.dp(this, 4));
        side.setSelector(Ui.selectorRing(this)); side.setDrawSelectorOnTop(true);
        side.setClipToPadding(false);
        side.setPadding(Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 20));
        BaseAdapter sideAdapter = new BaseAdapter() {
            public int getCount() { return names.size(); }
            public Object getItem(int position) { return names.get(position); }
            public long getItemId(int position) { return position; }
            public View getView(int position, View recycled, ViewGroup parent) {
                LinearLayout row;
                TextView label, count;
                if (recycled instanceof LinearLayout) {
                    row = (LinearLayout) recycled;
                    label = (TextView) row.getChildAt(0); count = (TextView) row.getChildAt(1);
                } else {
                    row = Ui.row(MainActivity.this);
                    row.setLayoutParams(new AbsListView.LayoutParams(-1, Ui.dp(MainActivity.this, 48)));
                    row.setPadding(Ui.dp(MainActivity.this, 14), 0, Ui.dp(MainActivity.this, 12), 0);
                    label = Ui.text(MainActivity.this, "", 14, Ui.TEXT);
                    label.setMaxLines(2); label.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
                    count = Ui.text(MainActivity.this, "", 11, Ui.MUTED);
                    LinearLayout.LayoutParams countParams = new LinearLayout.LayoutParams(-2, -2);
                    countParams.leftMargin = Ui.dp(MainActivity.this, 8);
                    row.addView(count, countParams);
                }
                String name = names.get(position);
                boolean chosen = name.equals(category);
                // Xtream groups are stored as "Movies · Action"; the page already says which kind.
                label.setText(name.equals("All") ? allLabel : name.replaceFirst("^(Movies|Series) · ", ""));
                label.setTextColor(chosen ? Ui.BG : Ui.TEXT);
                label.setTypeface(Typeface.DEFAULT, chosen ? Typeface.BOLD : Typeface.NORMAL);
                count.setText(String.valueOf(groups.get(name).size()));
                count.setTextColor(chosen ? Ui.BG : Ui.MUTED);
                row.setBackground(Ui.background(chosen ? Ui.TEXT : Ui.CARD, Ui.dp(MainActivity.this, 12)));
                return row;
            }
        };
        side.setAdapter(sideAdapter);
        columns.addView(side, new LinearLayout.LayoutParams(Ui.dp(this, 250), -1));

        // Left from the first column of the right side goes back to the categories.
        View.OnKeyListener posterKeys = (v, code, event) -> {
            if (code != KeyEvent.KEYCODE_DPAD_LEFT && code != KeyEvent.KEYCODE_MENU) return false;
            RecyclerView grid = (RecyclerView) v.getParent();
            int position = grid == null ? RecyclerView.NO_POSITION : grid.getChildAdapterPosition(v);
            if (position < 0 || position >= displayed.size()) return false;
            if (code == KeyEvent.KEYCODE_MENU) {
                if (event.getAction() == KeyEvent.ACTION_DOWN) itemOptions(displayed.get(position));
                return true;
            }
            if (position % posterColumns != 0) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) side.requestFocus();
            return true;
        };
        final ListView channels = kind.equals("live") ? channelList() : null;
        final RecyclerView posters = kind.equals("live") ? null : posterGrid(posterColumns, posterKeys);
        View content = channels != null ? channels : posters;
        LinearLayout.LayoutParams contentParams = new LinearLayout.LayoutParams(0, -1, 1);
        contentParams.leftMargin = Ui.dp(this, 14);
        columns.addView(content, contentParams);

        Runnable show = () -> {
            displayed.clear();
            displayed.addAll(groups.get(category));
            refreshAdapters();
            if (channels != null) channels.setSelection(0); else posters.scrollToPosition(0);
            pageSubtitle.setText((category.equals("All") ? allLabel : category.replaceFirst("^(Movies|Series) · ", "")) + " · "
                    + displayed.size() + " " + noun + " · Hold OK for options");
        };
        java.util.function.IntConsumer choose = position -> {
            if (position < 0 || position >= names.size() || names.get(position).equals(category)) return;
            category = names.get(position);
            sideAdapter.notifyDataSetChanged();
            show.run();
        };
        // Entering the column always lands on the category being shown, not the nearest row.
        side.setOnFocusChangeListener((v, focused) -> {
            outline(side, focused);
            if (focused) side.setSelectionFromTop(Math.max(0, names.indexOf(category)), side.getHeight() / 3);
        });
        // Posted so a newly chosen category has been laid out before focus moves into it.
        Runnable enterChannels = () -> { if (!displayed.isEmpty()) content.post(content::requestFocus); };
        // Moving through the list changes nothing; OK shows that category.
        side.setOnItemClickListener((parent, view, position, id) -> {
            choose.accept(position);
            enterChannels.run();
        });
        side.setOnKeyListener((v, code, event) -> {
            if (code != KeyEvent.KEYCODE_DPAD_RIGHT) return false;
            if (event.getAction() == KeyEvent.ACTION_DOWN) enterChannels.run();
            return true;
        });
        if (channels != null) {
            channels.setOnKeyListener((v, code, event) -> {
                if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                    if (event.getAction() == KeyEvent.ACTION_DOWN) side.requestFocus();
                    return true;
                }
                if (code == KeyEvent.KEYCODE_MENU && event.getAction() == KeyEvent.ACTION_DOWN) {
                    int selected = channels.getSelectedItemPosition();
                    if (selected >= 0 && selected < displayed.size()) { itemOptions(displayed.get(selected)); return true; }
                }
                return false;
            });
            // Only the column the remote is in gets the white outline. Posters draw their own.
            channels.setOnFocusChangeListener((v, focused) -> outline(channels, focused));
            outline(channels, false);
        }
        outline(side, false);

        show.run();
        side.setSelection(Math.max(0, names.indexOf(category) - 2));
    }

    private static final String[] SEARCH_TYPES = {"All", "TV channels", "Movies", "Series"};
    private static final int SEARCH_PREVIEW = 12;

    private void setSearchType(String type) {
        searchType = type;
        if (searchChips != null) for (int i = 0; i < searchChips.getChildCount(); i++)
            Ui.setChipSelected(this, (Button) searchChips.getChildAt(i), SEARCH_TYPES[i].equals(type));
        filter(searchQuery);
    }

    private Channel marker(String kind, String id, String name) {
        Channel c = new Channel(); c.kind = kind; c.id = id; c.name = name; return c;
    }
    private boolean isMarker(Channel c) { return c.kind.equals("header") || c.kind.equals("more"); }

    /** Search results grouped by type: TV channels, Movies, Series. */
    private void filterSearch(String search) {
        displayed.clear();
        String query = search.toLowerCase(Locale.ROOT).trim();
        List<Channel> live = new ArrayList<>(), movies = new ArrayList<>(), series = new ArrayList<>();
        if (!query.isEmpty()) for (Channel c : library.allChannels()) {
            if (!c.name.toLowerCase(Locale.ROOT).contains(query) && !c.group.toLowerCase(Locale.ROOT).contains(query)) continue;
            if (c.kind.equals("live")) live.add(c);
            else if (c.kind.equals("movie")) movies.add(c);
            else series.add(c);
        }
        addSection("TV channels", live);
        addSection("Movies", movies);
        addSection("Series", series);
        refreshAdapters();
        pageSubtitle.setText(query.isEmpty() ? "Type to search " + library.allChannels().size() + " titles"
                : live.size() + " channels · " + movies.size() + " movies · " + series.size() + " series");
    }

    private void addSection(String type, List<Channel> items) {
        if (items.isEmpty() || !(searchType.equals("All") || searchType.equals(type))) return;
        boolean all = searchType.equals("All");
        displayed.add(marker("header", type, type.toUpperCase(Locale.ROOT) + "  ·  " + items.size()));
        int shown = all ? Math.min(SEARCH_PREVIEW, items.size()) : Math.min(1000, items.size());
        displayed.addAll(items.subList(0, shown));
        if (all && items.size() > shown) displayed.add(marker("more", type, "See all " + items.size() + " in " + type + "  →"));
    }

    private void filter(String search) {
        if (page.equals("Search")) { filterSearch(search); return; }
        displayed.clear();
        String query = search.toLowerCase(Locale.ROOT).trim();
        for (Channel c : library.allChannels()) {
            if (page.equals("Favorites") && !library.favorites.contains(c.key())) continue;
            if (page.equals("Movies") && !c.kind.equals("movie")) continue;
            if (page.equals("Series") && !c.kind.equals("series")) continue;
            if (page.equals("TV") && !c.kind.equals("live")) continue;
            if (!page.equals("Search") && !category.equals("All") && !c.group.equals(category)) continue;
            if (!query.isEmpty() && !c.name.toLowerCase(Locale.ROOT).contains(query) && !c.group.toLowerCase(Locale.ROOT).contains(query)) continue;
            displayed.add(c);
        }
        refreshAdapters();
        pageSubtitle.setText(displayed.size() + " results · Hold OK for options");
    }

    private void toggleFavorite(Channel channel) {
        library.toggleFavorite(channel);
        refreshAdapters();
        if (page.equals("Favorites")) filter("");
    }
    private void play(Channel channel) { play(channel, null); }

    private void download(Channel channel) {
        android.widget.Toast.makeText(this, Downloads.add(this, channel, library.playlists), android.widget.Toast.LENGTH_LONG).show();
    }

    /** Hold OK on a title anywhere: films and episodes can be downloaded, series open their episode list. */
    private void itemOptions(Channel channel) {
        if (channel.kind.equals("live")) {
            toggleFavorite(channel);
            android.widget.Toast.makeText(this, library.favorites.contains(channel.key()) ? "Added to favourites" : "Removed from favourites", android.widget.Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (channel.kind.equals("series")) {
            labels.add("Choose episodes to download"); actions.add(() -> showEpisodes(channel));
        } else if (Downloads.saved(this, channel.key()) != null) {
            labels.add("Downloaded ✓  ·  open Downloads"); actions.add(() -> showPage("Downloads"));
        } else {
            labels.add("Download"); actions.add(() -> download(channel));
        }
        if (!channel.kind.equals("episode")) {
            labels.add(library.favorites.contains(channel.key()) ? "Remove from favourites" : "Add to favourites");
            actions.add(() -> toggleFavorite(channel));
        }
        new AlertDialog.Builder(this).setTitle(channel.name)
                .setItems(labels.toArray(new String[0]), (dialog, which) -> actions.get(which).run())
                .setNegativeButton("Cancel", null).show();
    }

    private final android.os.Handler downloadTicker = new android.os.Handler(android.os.Looper.getMainLooper());

    private void showDownloads() {
        LinearLayout body = Ui.column(this);
        android.widget.ScrollView scroll = new android.widget.ScrollView(this);
        LinearLayout rows = Ui.column(this);
        rows.setPadding(Ui.dp(this, 4), Ui.dp(this, 8), Ui.dp(this, 4), Ui.dp(this, 24));
        scroll.addView(rows);
        body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        pageFrame.addView(body);
        List<TextView> details = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        Runnable refresh = new Runnable() {
            @Override public void run() {
                if (!"Downloads".equals(page) || body.getParent() == null) return;
                List<Downloads.Item> items = Downloads.list(MainActivity.this);
                pageSubtitle.setText(Downloads.size(Downloads.freeBytes(MainActivity.this)) + " free · downloads pause while you stream");
                List<String> now = new ArrayList<>();
                for (Downloads.Item item : items) now.add(item.key());
                if (!now.equals(keys) || rows.getChildCount() == 0) {
                    keys.clear(); keys.addAll(now); details.clear(); rows.removeAllViews();
                    if (items.isEmpty()) rows.addView(Ui.text(MainActivity.this, "Nothing downloaded yet. Hold OK on a film or episode to download it.", 15, Ui.MUTED), Ui.lp(MainActivity.this, -1, 40, 12));
                    for (Downloads.Item item : items) {
                        LinearLayout card = Ui.column(MainActivity.this);
                        card.setPadding(Ui.dp(MainActivity.this, 18), Ui.dp(MainActivity.this, 12), Ui.dp(MainActivity.this, 18), Ui.dp(MainActivity.this, 12));
                        // Full-width rows get a ring but no zoom: scaling them would push their edges off screen.
                        card.setFocusable(true); card.setClickable(true);
                        card.setBackground(Ui.focusBackground(MainActivity.this, false, Ui.CARD));
                        card.setOnFocusChangeListener((v, focused) -> v.setBackground(Ui.focusBackground(MainActivity.this, focused, Ui.CARD)));
                        TextView title = Ui.text(MainActivity.this, item.channel.name, 16, Ui.TEXT); Ui.bold(title);
                        title.setSingleLine(true); title.setEllipsize(android.text.TextUtils.TruncateAt.END);
                        card.addView(title, Ui.lp(MainActivity.this, -1, 24, 0));
                        TextView detail = Ui.text(MainActivity.this, "", 13, Ui.MUTED);
                        card.addView(detail, Ui.lp(MainActivity.this, -1, 20, 4));
                        details.add(detail);
                        String key = item.key();
                        card.setOnClickListener(v -> downloadOptions(key));
                        rows.addView(card, Ui.lp(MainActivity.this, -1, -2, 10));
                    }
                    if (rows.getChildCount() > 0 && !items.isEmpty()) rows.getChildAt(0).requestFocus();
                }
                for (int i = 0; i < items.size() && i < details.size(); i++) details.get(i).setText(downloadStatus(items.get(i)));
                downloadTicker.postDelayed(this, 1000);
            }
        };
        downloadTicker.removeCallbacksAndMessages(null);
        refresh.run();
    }

    private String downloadStatus(Downloads.Item item) {
        String amount = item.total > 0 ? Downloads.size(item.done) + " of " + Downloads.size(item.total) + " · " + (item.done * 100 / item.total) + "%" : Downloads.size(item.done);
        switch (item.state) {
            case Downloads.DONE: return "Ready to watch · " + Downloads.size(item.total);
            case Downloads.ACTIVE: return "Downloading · " + amount;
            case Downloads.PAUSED: return "Paused · " + amount;
            case Downloads.FAILED: return item.error;
            default: return (Downloads.isStreaming() ? "Waiting while you watch · " : item.error.isEmpty() ? "Waiting · " : item.error + " · ") + amount;
        }
    }

    private void downloadOptions(String key) {
        Downloads.Item item = Downloads.find(this, key);
        if (item == null) return;
        List<String> labels = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();
        if (item.state == Downloads.DONE) { labels.add("Watch"); actions.add(() -> play(Downloads.playable(item, library.playlists))); }
        else if (item.state == Downloads.PAUSED || item.state == Downloads.FAILED) { labels.add(item.state == Downloads.FAILED ? "Try again" : "Resume"); actions.add(() -> Downloads.resume(this, key)); }
        else { labels.add("Pause"); actions.add(() -> Downloads.pause(this, key)); }
        labels.add("Delete"); actions.add(() -> new AlertDialog.Builder(this).setTitle("Delete this download?").setMessage(item.channel.name)
                .setPositiveButton("Delete", (d, w) -> Downloads.delete(this, key)).setNegativeButton("Keep", null).show());
        new AlertDialog.Builder(this).setTitle(item.channel.name)
                .setItems(labels.toArray(new String[0]), (dialog, which) -> actions.get(which).run())
                .setNegativeButton("Close", null).show();
    }

    /** episodes: the rest of the season list, so the player can offer next and previous episode. */
    private void play(Channel channel, List<Channel> episodes) {
        if (channel.kind.equals("series")) { showEpisodes(channel); return; }
        library.recordRecent(channel);
        returningFromPlayer = true;
        Intent intent = new Intent(this, PlayerActivity.class);
        intent.putExtra("channel", channel.toJson().toString());
        if (episodes != null) {
            org.json.JSONArray list = new org.json.JSONArray();
            int at = 0;
            for (int i = 0; i < episodes.size(); i++) if (episodes.get(i).key().equals(channel.key())) at = i;
            for (int i = Math.max(0, at - 20); i < Math.min(episodes.size(), at + 120); i++) list.put(episodes.get(i).toJson());
            intent.putExtra("episodes", list.toString());
        }
        startActivity(intent);
    }

    @Override protected void onResume() {
        super.onResume();
        if (library != null) Downloads.start(this);
        if (returningFromPlayer && pageFrame != null) {
            returningFromPlayer = false;
            showPage(page);
        }
    }

    private void showEpisodes(Channel series) {
        Playlist source = null;
        for (Playlist p : library.playlists) if (p.id.equals(series.playlistId)) { source = p; break; }
        if (source == null) { message("Playlist unavailable"); return; }
        Playlist playlist = source;
        pageSubtitle.setText("Loading episodes for " + series.name + "…");
        if (page.equals("Home")) android.widget.Toast.makeText(this, "Loading episodes…", android.widget.Toast.LENGTH_SHORT).show();
        io.execute(() -> {
            try {
                List<Channel> episodes = XtreamLoader.episodes(playlist, series, getContentResolver());
                runOnUiThread(() -> {
                    pageSubtitle.setText(series.name + " · " + episodes.size() + " episodes");
                    if (episodes.isEmpty()) { message("No episodes found"); return; }
                    if (isFinishing() || isDestroyed()) return;
                    new SeriesScreen(this, series, episodes, library, new SeriesScreen.Actions() {
                        @Override public void play(Channel episode, List<Channel> all) { MainActivity.this.play(episode, all); }
                        @Override public void download(Channel episode) { MainActivity.this.download(episode); }
                    }).show();
                });
            } catch (Exception e) { runOnUiThread(() -> message("Could not load episodes: " + safeError(e))); }
        });
    }

    /** One movie or series tile. Views are built once and only their content changes on bind. */
    private final class PosterHolder extends RecyclerView.ViewHolder {
        private final TextView fallback, name;
        private final ImageView poster, star;

        PosterHolder() {
            super(new FrameLayout(MainActivity.this));
            FrameLayout box = (FrameLayout) itemView;
            box.setLayoutParams(new RecyclerView.LayoutParams(-1, -2));
            box.setPadding(Ui.dp(MainActivity.this, 6), 0, Ui.dp(MainActivity.this, 6), Ui.dp(MainActivity.this, 14));
            box.setClipChildren(false);
            LinearLayout card = Ui.column(MainActivity.this);
            card.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            FrameLayout art = Ui.art(MainActivity.this, Ui.SOFT);
            fallback = Ui.text(MainActivity.this, "", 13, Ui.MUTED);
            fallback.setGravity(Gravity.CENTER); fallback.setMaxLines(4);
            fallback.setPadding(Ui.dp(MainActivity.this, 10), 0, Ui.dp(MainActivity.this, 10), 0);
            art.addView(fallback, new FrameLayout.LayoutParams(-1, -1));
            poster = new ImageView(MainActivity.this);
            poster.setScaleType(ImageView.ScaleType.CENTER_CROP);
            art.addView(poster, new FrameLayout.LayoutParams(-1, -1));
            star = Ui.icon(MainActivity.this, R.drawable.ic_star, 18, Ui.GOLD);
            FrameLayout.LayoutParams sp = new FrameLayout.LayoutParams(Ui.dp(MainActivity.this, 18), Ui.dp(MainActivity.this, 18), Gravity.TOP | Gravity.END);
            sp.setMargins(0, Ui.dp(MainActivity.this, 8), Ui.dp(MainActivity.this, 8), 0);
            art.addView(star, sp);
            card.addView(art, Ui.lp(MainActivity.this, -1, 190, 0));
            name = Ui.text(MainActivity.this, "", 13, Ui.TEXT); Ui.bold(name);
            name.setMaxLines(2); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            name.setGravity(Gravity.TOP);
            card.addView(name, Ui.lp(MainActivity.this, -1, 38, 8));
            card.setPadding(Ui.dp(MainActivity.this, 6), Ui.dp(MainActivity.this, 8), Ui.dp(MainActivity.this, 6), 0);
            box.setDescendantFocusability(ViewGroup.FOCUS_BLOCK_DESCENDANTS);
            Ui.tileFocus(MainActivity.this, box, art);
            box.setOnClickListener(v -> { int p = getBindingAdapterPosition(); if (p >= 0 && p < displayed.size()) play(displayed.get(p)); });
            box.setOnLongClickListener(v -> {
                int p = getBindingAdapterPosition();
                if (p >= 0 && p < displayed.size()) itemOptions(displayed.get(p));
                return true;
            });
            box.addView(card);
        }

        void bind(Channel c) {
            fallback.setText(c.name);
            name.setText(c.name);
            star.setVisibility(library.favorites.contains(c.key()) ? View.VISIBLE : View.GONE);
            ImageLoader.into(poster, c.logo);
        }
    }

    private final class ChannelAdapter extends BaseAdapter {
        public int getCount() { return displayed.size(); }
        public Object getItem(int position) { return displayed.get(position); }
        public long getItemId(int position) { return position; }
        @Override public boolean areAllItemsEnabled() { return false; }
        @Override public boolean isEnabled(int position) { return !displayed.get(position).kind.equals("header"); }
        public View getView(int position, View recycled, ViewGroup parent) {
            Channel c = displayed.get(position);
            if (c.kind.equals("header")) {
                TextView h = Ui.text(MainActivity.this, c.name, 12, Ui.MUTED);
                Ui.bold(h); h.setLetterSpacing(0.12f);
                h.setPadding(Ui.dp(MainActivity.this, 6), Ui.dp(MainActivity.this, 10), 0, 0);
                h.setLayoutParams(new AbsListView.LayoutParams(-1, Ui.dp(MainActivity.this, 40)));
                h.setGravity(Gravity.BOTTOM);
                return h;
            }
            if (c.kind.equals("more")) {
                TextView more = Ui.text(MainActivity.this, c.name, 14, Ui.ACCENT);
                Ui.bold(more);
                more.setPadding(Ui.dp(MainActivity.this, 18), 0, 0, 0);
                more.setLayoutParams(new AbsListView.LayoutParams(-1, Ui.dp(MainActivity.this, 48)));
                more.setBackground(Ui.background(Ui.CARD, Ui.dp(MainActivity.this, 12)));
                return more;
            }
            LinearLayout row;
            if (recycled instanceof LinearLayout && "channel-row".equals(recycled.getTag())) {
                row = (LinearLayout) recycled; row.removeAllViews();
            } else {
                row = Ui.row(MainActivity.this);
                row.setTag("channel-row");
            }
            AbsListView.LayoutParams rp = new AbsListView.LayoutParams(-1, Ui.dp(MainActivity.this, 64));
            row.setLayoutParams(rp);
            row.setPadding(Ui.dp(MainActivity.this, 12), 0, Ui.dp(MainActivity.this, 16), 0);
            row.setBackground(Ui.background(Ui.CARD, Ui.dp(MainActivity.this, 12)));
            FrameLayout logoBox = Ui.circleLogo(MainActivity.this, c.name, c.logo, 44);
            LinearLayout.LayoutParams lbp = new LinearLayout.LayoutParams(Ui.dp(MainActivity.this, 44), Ui.dp(MainActivity.this, 44));
            row.addView(logoBox, lbp);
            LinearLayout words = Ui.column(MainActivity.this);
            words.setPadding(Ui.dp(MainActivity.this, 14), 0, 0, 0);
            TextView name = Ui.text(MainActivity.this, c.name, 16, Ui.TEXT); Ui.bold(name);
            name.setSingleLine(true); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            Programme current = epg.current(c);
            TextView details = Ui.text(MainActivity.this, current == null ? c.group : current.title + "  ·  " + c.group, 12, Ui.MUTED);
            details.setSingleLine(true); details.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(name, Ui.lp(MainActivity.this, -1, 24, 0));
            words.addView(details, Ui.lp(MainActivity.this, -1, 18, 2));
            row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            if (c.kind.equals("live")) row.addView(Ui.badge(MainActivity.this, "LIVE", Ui.LIVE));
            else if (page.equals("Search")) row.addView(Ui.badge(MainActivity.this, c.kind.equals("movie") ? "MOVIE" : "SERIES", Ui.ACCENT));
            if (library.favorites.contains(c.key())) {
                ImageView star = Ui.icon(MainActivity.this, R.drawable.ic_star, 20, Ui.GOLD);
                LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Ui.dp(MainActivity.this, 20), Ui.dp(MainActivity.this, 20));
                sp.leftMargin = Ui.dp(MainActivity.this, 12);
                row.addView(star, sp);
            }
            return row;
        }
    }

    private void showPlaylists() {
        pageSubtitle.setText("Xtream Codes, M3U links and files · add as many as you like");
        LinearLayout body = Ui.column(this);
        pageFrame.addView(body, new FrameLayout.LayoutParams(-1, -1));
        LinearLayout actions = Ui.row(this);
        Button xtream = Ui.pill(this, "Add Xtream Codes", true); xtream.setOnClickListener(v -> xtreamDialog());
        Button m3u = Ui.button(this, "Add M3U link"); m3u.setOnClickListener(v -> m3uDialog(null));
        Button file = Ui.button(this, "Import M3U file"); file.setOnClickListener(v -> pickM3uFile());
        for (Button b : new Button[]{xtream, m3u, file}) {
            LinearLayout.LayoutParams p = Ui.lp(this, -2, 44, 0); p.rightMargin = Ui.dp(this, 12); actions.addView(b, p);
        }
        body.addView(actions, Ui.lp(this, -1, 60, 8));
        body.setClipToPadding(false);
        ScrollView scroll = new ScrollView(this);
        LinearLayout items = Ui.column(this);
        scroll.addView(items);
        for (Playlist p : library.playlists) {
            int count = library.channels.get(p.id) == null ? 0 : library.channels.get(p.id).size();
            LinearLayout row = Ui.row(this);
            row.setPadding(Ui.dp(this, 18), 0, Ui.dp(this, 18), 0);
            Ui.focusCard(this, row, Ui.CARD);
            LinearLayout words = Ui.column(this);
            TextView pn = Ui.text(this, p.name, 17, Ui.TEXT); Ui.bold(pn);
            words.addView(pn, Ui.lp(this, -1, 26, 0));
            words.addView(Ui.text(this, count + " titles  ·  " + (p.updatedAt == 0 ? "never refreshed" : "updated " + new SimpleDateFormat("MMM d, h:mm a", Locale.getDefault()).format(new Date(p.updatedAt))), 12, Ui.MUTED), Ui.lp(this, -1, 18, 2));
            row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(Ui.badge(this, p.type.toUpperCase(Locale.ROOT), Ui.ACCENT));
            row.setOnClickListener(v -> playlistOptions(p));
            items.addView(row, Ui.lp(this, -1, 64, 8));
        }
        if (library.playlists.isEmpty()) items.addView(Ui.text(this, "No playlists yet — add one above to get started.", 16, Ui.MUTED), Ui.lp(this, -1, 60, 16));
        body.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    }

    private void m3uDialog(String source) {
        LinearLayout fields = dialogFields();
        EditText name = Ui.input(this, "Playlist name");
        EditText url = Ui.input(this, "https://…/playlist.m3u");
        EditText guide = Ui.input(this, "XMLTV guide URL (optional)");
        fields.addView(name, Ui.lp(this, -1, 52, 8));
        if (source == null) fields.addView(url, Ui.lp(this, -1, 52, 10));
        fields.addView(guide, Ui.lp(this, -1, 52, 10));
        new AlertDialog.Builder(this).setTitle(source == null ? "Add M3U URL" : "Add M3U file")
                .setView(fields).setNegativeButton("Cancel", null)
                .setPositiveButton("Import", (dialog, which) -> {
                    Playlist p = new Playlist(); p.type = "m3u";
                    p.name = name.getText().toString().trim().isEmpty() ? "M3U Playlist" : name.getText().toString().trim();
                    p.source = source == null ? url.getText().toString().trim() : source;
                    p.epgUrl = guide.getText().toString().trim();
                    importPlaylist(p);
                }).show();
    }

    private void xtreamDialog() {
        LinearLayout fields = dialogFields();
        EditText name = Ui.input(this, "Playlist name");
        EditText server = Ui.input(this, "http://server.example:8080");
        EditText username = Ui.input(this, "Username");
        EditText password = Ui.input(this, "Password");
        password.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        for (EditText e : new EditText[]{name, server, username, password}) fields.addView(e, Ui.lp(this, -1, 52, 9));
        new AlertDialog.Builder(this).setTitle("Add Xtream Codes")
                .setView(fields).setNegativeButton("Cancel", null)
                .setPositiveButton("Import", (dialog, which) -> {
                    Playlist p = new Playlist(); p.type = "xtream";
                    p.name = name.getText().toString().trim().isEmpty() ? "Xtream Playlist" : name.getText().toString().trim();
                    p.source = server.getText().toString().trim();
                    p.username = username.getText().toString().trim();
                    p.password = password.getText().toString();
                    try {
                        p.epgUrl = p.source.replaceAll("/+$", "") + "/xmltv.php?username=" + URLEncoder.encode(p.username, "UTF-8") + "&password=" + URLEncoder.encode(p.password, "UTF-8");
                    } catch (Exception ignored) { }
                    importPlaylist(p);
                }).show();
    }

    private LinearLayout dialogFields() {
        LinearLayout box = Ui.column(this);
        box.setPadding(Ui.dp(this, 20), 0, Ui.dp(this, 20), 0);
        return box;
    }
    private void pickM3uFile() {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.setType("*/*"); intent.addCategory(Intent.CATEGORY_OPENABLE);
        startActivityForResult(intent, PICK_M3U);
    }
    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == PICK_M3U && result == RESULT_OK && data != null && data.getData() != null) {
            try { getContentResolver().takePersistableUriPermission(data.getData(), Intent.FLAG_GRANT_READ_URI_PERMISSION); }
            catch (Exception ignored) { }
            m3uDialog(data.getData().toString());
        }
    }

    private void importPlaylist(Playlist p) {
        if (p.source.isEmpty()) { message("Enter a playlist URL or choose a file"); return; }
        pageSubtitle.setText("Importing " + p.name + "…");
        io.execute(() -> {
            try {
                List<Channel> channels = p.type.equals("xtream") ? XtreamLoader.load(p, getContentResolver()) : M3uLoader.load(p, getContentResolver());
                library.add(p, channels);
                runOnUiThread(() -> { showPage("TV"); message("Imported " + channels.size() + " titles"); });
            } catch (Exception e) {
                runOnUiThread(() -> { pageSubtitle.setText("Import failed"); message("Import failed: " + safeError(e)); });
            }
        });
    }
    private String safeError(Exception e) {
        String message = e.getMessage();
        if (message == null) return e.getClass().getSimpleName();
        int q = message.indexOf("?username=");
        if (q >= 0) message = message.substring(0, q) + "?…";
        return message.length() > 120 ? message.substring(0, 120) : message;
    }
    private void playlistOptions(Playlist p) {
        String[] options = {"Refresh playlist", "Refresh guide", "Change guide URL", "Remove playlist"};
        new AlertDialog.Builder(this).setTitle(p.name).setItems(options, (dialog, index) -> {
            if (index == 0) importPlaylist(p);
            else if (index == 1) refreshEpg(p);
            else if (index == 2) {
                EditText field = Ui.input(this, "XMLTV guide URL"); field.setText(p.epgUrl);
                new AlertDialog.Builder(this).setTitle("Guide URL").setView(field).setNegativeButton("Cancel", null)
                        .setPositiveButton("Save", (d, w) -> { p.epgUrl = field.getText().toString().trim(); library.save(); }).show();
            } else new AlertDialog.Builder(this).setTitle("Remove " + p.name + "?").setNegativeButton("Cancel", null)
                    .setPositiveButton("Remove", (d, w) -> { library.remove(p); showPlaylists(); }).show();
        }).show();
    }

    private void showGuide() {
        pageSubtitle.setText("Current and upcoming programmes · XMLTV");
        LinearLayout body = Ui.column(this);
        pageFrame.addView(body, new FrameLayout.LayoutParams(-1, -1));
        Button refresh = Ui.pill(this, "Refresh all guides", false);
        refresh.setOnClickListener(v -> { for (Playlist p : library.playlists) if (!p.epgUrl.isEmpty()) refreshEpg(p); });
        body.addView(refresh, Ui.lp(this, 190, 40, 8));
        List<Channel> channels = library.allChannels();
        ListView guide = new ListView(this);
        guide.setDividerHeight(Ui.dp(this, 6)); guide.setDivider(null);
        guide.setSelector(Ui.selectorRing(this)); guide.setDrawSelectorOnTop(true);
        guide.setPadding(Ui.dp(this, 4), Ui.dp(this, 10), Ui.dp(this, 4), Ui.dp(this, 20)); guide.setClipToPadding(false);
        guide.setAdapter(new BaseAdapter() {
            public int getCount() { return channels.size(); }
            public Object getItem(int i) { return channels.get(i); }
            public long getItemId(int i) { return i; }
            public View getView(int i, View old, ViewGroup parent) {
                Channel c = channels.get(i);
                Programme now = epg.current(c), next = epg.next(c);
                LinearLayout row = Ui.row(MainActivity.this);
                row.setLayoutParams(new AbsListView.LayoutParams(-1, Ui.dp(MainActivity.this, 66)));
                row.setPadding(Ui.dp(MainActivity.this, 16), 0, Ui.dp(MainActivity.this, 16), 0);
                row.setBackground(Ui.background(Ui.CARD, Ui.dp(MainActivity.this, 12)));
                TextView name = Ui.text(MainActivity.this, c.name, 15, Ui.TEXT); Ui.bold(name);
                name.setSingleLine(true); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
                row.addView(name, new LinearLayout.LayoutParams(Ui.dp(MainActivity.this, 200), -2));
                LinearLayout info = Ui.column(MainActivity.this);
                TextView nowText = Ui.text(MainActivity.this, now == null ? "No guide data" : now.title, 14, now == null ? Ui.MUTED : Ui.TEXT);
                nowText.setSingleLine(true); nowText.setEllipsize(android.text.TextUtils.TruncateAt.END);
                info.addView(nowText, Ui.lp(MainActivity.this, -1, 22, 0));
                if (now != null) {
                    float f = (System.currentTimeMillis() - now.start) / (float) Math.max(1, now.stop - now.start);
                    info.addView(Ui.progress(MainActivity.this, f), Ui.lp(MainActivity.this, -1, 3, 4));
                }
                if (next != null) {
                    TextView nt = Ui.text(MainActivity.this, next.timeLabel() + "  " + next.title, 12, Ui.MUTED);
                    nt.setSingleLine(true); nt.setEllipsize(android.text.TextUtils.TruncateAt.END);
                    info.addView(nt, Ui.lp(MainActivity.this, -1, 18, 3));
                }
                row.addView(info, new LinearLayout.LayoutParams(0, -2, 1));
                return row;
            }
        });
        guide.setOnItemClickListener((parent, view, position, id) -> play(channels.get(position)));
        body.addView(guide, new LinearLayout.LayoutParams(-1, 0, 1));
    }
    private void refreshEpg(Playlist p) {
        pageSubtitle.setText("Updating guide for " + p.name + "…");
        io.execute(() -> {
            try {
                List<Channel> list = library.channels.get(p.id);
                int count = epg.refresh(p, list == null ? new ArrayList<>() : list);
                runOnUiThread(() -> { pageSubtitle.setText("Loaded " + count + " guide programmes"); if (page.equals("Guide")) showGuide(); });
            } catch (Exception e) { runOnUiThread(() -> message("Guide update failed: " + safeError(e))); }
        });
    }

    /** "Which channel has it": look up the broadcaster among the user's channels and check the guide. */
    private void whichChannel(SportsData.Event event) {
        Toast.makeText(this, "Finding channels for " + event.title() + "…", Toast.LENGTH_SHORT).show();
        io.execute(() -> {
            // Event channels are renamed after the match they carry, so refresh live names first (at most every 5 minutes).
            if (System.currentTimeMillis() - lastLiveRefresh > 5 * 60 * 1000L) {
                for (Playlist p : new ArrayList<>(library.playlists)) {
                    if (!p.type.equals("xtream")) continue;
                    try { library.replaceLive(p, XtreamLoader.loadLive(p, getContentResolver())); lastLiveRefresh = System.currentTimeMillis(); }
                    catch (Exception ignored) { }
                }
            }
            List<ChannelMatcher.Match> matches = ChannelMatcher.find(event, library, epg);
            runOnUiThread(() -> showMatches(event, matches));
        });
    }

    private void showMatches(SportsData.Event event, List<ChannelMatcher.Match> matches) {
        LinearLayout box = Ui.column(this);
        box.setPadding(Ui.dp(this, 22), Ui.dp(this, 8), Ui.dp(this, 22), Ui.dp(this, 4));
        String when = new SimpleDateFormat("EEE h:mm a", Locale.getDefault()).format(new Date(event.start));
        TextView head = Ui.text(this, event.title(), 18, Ui.TEXT); Ui.bold(head);
        box.addView(head, Ui.lp(this, -1, 28, 0));
        String on = event.broadcasters.isEmpty() ? "no broadcaster listed" : android.text.TextUtils.join(", ", event.broadcasters);
        box.addView(Ui.text(this, event.league + " · " + when + " · " + on, 12, Ui.MUTED), Ui.lp(this, -1, 20, 2));
        ScrollView scroll = new ScrollView(this);
        LinearLayout list = Ui.column(this);
        scroll.addView(list);
        AlertDialog[] dialog = new AlertDialog[1];
        if (matches.isEmpty()) {
            TextView none = Ui.text(this, "None of your channels matches this event. Refresh your guide so programmes near kick-off can be checked, or add a playlist with the right sports channels.", 14, Ui.MUTED);
            none.setGravity(Gravity.TOP);
            list.addView(none, Ui.lp(this, -1, -2, 14));
        }
        for (ChannelMatcher.Match m : matches) {
            LinearLayout row = Ui.row(this);
            row.setPadding(Ui.dp(this, 14), Ui.dp(this, 8), Ui.dp(this, 14), Ui.dp(this, 8));
            row.setFocusable(true); row.setClickable(true);
            row.setBackground(Ui.focusBackground(this, false, Ui.CARD));
            row.setOnFocusChangeListener((v, focused) -> v.setBackground(Ui.focusBackground(this, focused, Ui.CARD)));
            LinearLayout words = Ui.column(this);
            TextView name = Ui.text(this, m.channel.name, 15, Ui.TEXT); Ui.bold(name);
            name.setSingleLine(true); name.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(name, Ui.lp(this, -1, 22, 0));
            TextView detail = Ui.text(this, m.playlist + " · " + m.reason, 12, Ui.MUTED);
            detail.setSingleLine(true); detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
            words.addView(detail, Ui.lp(this, -1, 18, 2));
            row.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
            row.addView(Ui.badge(this, m.quality, m.rank >= 3 ? Ui.ACCENT : Ui.MUTED));
            row.setOnClickListener(v -> { dialog[0].dismiss(); play(m.channel); });
            list.addView(row, Ui.lp(this, -1, 58, 8));
        }
        box.addView(scroll, new LinearLayout.LayoutParams(-1, Ui.dp(this, 300)));
        dialog[0] = new AlertDialog.Builder(this).setTitle("Which channel has it")
                .setView(box).setNegativeButton("Close", null).show();
    }

    private void showSettings() {
        pageSubtitle.setText("Playback, sources and about");
        ScrollView scroll = new ScrollView(this);
        scroll.setVerticalScrollBarEnabled(false);
        LinearLayout body = Ui.column(this);
        body.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 20));
        scroll.addView(body);
        pageFrame.addView(scroll, new FrameLayout.LayoutParams(-1, -1));
        settingsCard(body, "Playback", "Media3 ExoPlayer with a 30–90 second buffer, hardware decoding, decoder fallback and automatic reconnects.");
        settingsCard(body, "Sources", "Xtream Codes, M3U links and files, XMLTV guides. Credentials are stored encrypted on this device.");
        addIntegrationCards(body);
        settingsCard(body, "About", "OpenWave TV is independent open-source software. It ships with no channels or subscriptions; use only sources you are allowed to access.");
        Button playlist = Ui.pill(this, "Manage playlists", true);
        playlist.setOnClickListener(v -> showPage("Playlists"));
        body.addView(playlist, Ui.lp(this, 190, 44, 16));
    }

    private void addIntegrationCards(LinearLayout body) {
        Integrations integ = new Integrations(this);
        TextView heading = Ui.text(this, "Integrations", 20, Ui.TEXT); Ui.bold(heading);
        body.addView(heading, Ui.lp(this, -1, 30, 22));

        boolean connected = integ.openSubtitlesConfigured();
        LinearLayout os = integrationCard(body, "OpenSubtitles",
                (connected ? "Connected as " + integ.username() + " · language " + integ.subtitleLanguage() + ". " : "Not connected (free source in use). ") +
                "Optional. Subtitle search already works without any account (free source). Connect your own opensubtitles.com account and API key to also list its results. Open the captions menu while playing and choose Find subtitles.");
        LinearLayout osButtons = Ui.row(this);
        Button connect = Ui.pill(this, connected ? "Edit" : "Connect", !connected);
        connect.setOnClickListener(v -> openSubtitlesDialog(integ));
        osButtons.addView(connect, Ui.lp(this, -2, 40, 0));
        if (connected) {
            Button off = Ui.button(this, "Disconnect");
            off.setOnClickListener(v -> { integ.clearOpenSubtitles(); showPage("Settings"); });
            LinearLayout.LayoutParams op = Ui.lp(this, -2, 40, 0); op.leftMargin = Ui.dp(this, 10);
            osButtons.addView(off, op);
        }
        os.addView(osButtons, Ui.lp(this, -1, 40, 12));

        LinearLayout intro = integrationCard(body, "IntroDB",
                "Skip intro, and Finish/Skip credits as the end credits start, from a free community database. Nothing to connect. Titles are looked up by name on Cinemeta (no account) to find their IMDb id.");
        Button toggle = Ui.pill(this, integ.introDbEnabled() ? "On" : "Off", integ.introDbEnabled());
        toggle.setOnClickListener(v -> { integ.setIntroDbEnabled(!integ.introDbEnabled()); showPage("Settings"); });
        intro.addView(toggle, Ui.lp(this, 100, 40, 12));
    }

    private LinearLayout integrationCard(LinearLayout body, String title, String text) {
        LinearLayout card = Ui.column(this);
        card.setPadding(Ui.dp(this, 20), Ui.dp(this, 14), Ui.dp(this, 20), Ui.dp(this, 16));
        card.setBackground(Ui.focusBackground(this, false, Ui.CARD));
        TextView t = Ui.text(this, title, 17, Ui.TEXT); Ui.bold(t);
        card.addView(t, Ui.lp(this, -1, 26, 0));
        TextView d = Ui.text(this, text, 14, Ui.MUTED);
        d.setGravity(Gravity.TOP); d.setLineSpacing(Ui.dp(this, 3), 1f);
        card.addView(d, Ui.lp(this, -1, -2, 4));
        body.addView(card, Ui.lp(this, -1, -2, 10));
        return card;
    }

    private void openSubtitlesDialog(Integrations integ) {
        LinearLayout fields = dialogFields();
        EditText key = Ui.input(this, "API key");
        EditText user = Ui.input(this, "Username (not your email)");
        EditText pass = Ui.input(this, "Password");
        pass.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        EditText lang = Ui.input(this, "Subtitle language code, e.g. en");
        user.setText(integ.username()); lang.setText(integ.subtitleLanguage());
        for (EditText e : new EditText[]{key, user, pass, lang}) fields.addView(e, Ui.lp(this, -1, 50, 9));
        new AlertDialog.Builder(this).setTitle("Connect OpenSubtitles").setView(fields)
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Sign in", (d, w) -> {
                    String k = key.getText().toString().trim(), u = user.getText().toString().trim(), p = pass.getText().toString();
                    if (k.isEmpty() || u.isEmpty() || p.isEmpty()) { message("Enter the API key, username and password"); return; }
                    integ.saveOpenSubtitles(k, u, p, lang.getText().toString().trim().toLowerCase(Locale.ROOT));
                    pageSubtitle.setText("Checking OpenSubtitles sign-in…");
                    io.execute(() -> {
                        try {
                            new OpenSubtitles(integ).login();
                            runOnUiThread(() -> { Toast.makeText(this, "OpenSubtitles connected", Toast.LENGTH_LONG).show(); showPage("Settings"); });
                        } catch (Exception e) {
                            integ.clearOpenSubtitles();
                            runOnUiThread(() -> { message("Sign-in failed: " + safeError(e)); showPage("Settings"); });
                        }
                    });
                }).show();
    }

    private void settingsCard(LinearLayout body, String title, String text) {
        LinearLayout card = Ui.column(this);
        card.setPadding(Ui.dp(this, 20), Ui.dp(this, 14), Ui.dp(this, 20), Ui.dp(this, 16));
        card.setBackground(Ui.focusBackground(this, false, Ui.CARD));
        TextView t = Ui.text(this, title, 17, Ui.TEXT); Ui.bold(t);
        card.addView(t, Ui.lp(this, -1, 26, 0));
        TextView d = Ui.text(this, text, 14, Ui.MUTED);
        d.setGravity(Gravity.TOP); d.setLineSpacing(Ui.dp(this, 3), 1f);
        card.addView(d, Ui.lp(this, -1, -2, 4));
        body.addView(card, Ui.lp(this, -1, -2, 10));
    }

    private void message(String value) { new AlertDialog.Builder(this).setMessage(value).setPositiveButton("OK", null).show(); }
    @Override public void onBackPressed() { if (!page.equals("Home")) showPage("Home"); else super.onBackPressed(); }
    @Override protected void onDestroy() { super.onDestroy(); io.shutdownNow(); }
}
