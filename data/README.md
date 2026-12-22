# Data directory

Generated / scraped datasets are intentionally **not committed** to this public repository
(see `.gitignore`). They can be rebuilt with the scripts in `tools/`:

| File | Regenerate with | Notes |
|---|---|---|
| `parroto_catalog.json` | `python3 tools/sync_parroto_catalog.py` | Public course catalog (25 topics / 1,712 lessons), requires Node + Chrome for short-lived public token capture |
| `parroto_video_ids.json` | `node tools/parroto_resolve_ids.mjs` | YouTube IDs resolved from lesson pages |
| `youtube_corpus.json` | `python3 tools/sync_parroto_corpus.py` | Full playable corpus (764 courses / 20,041 sentences), built from `yt-dlp` subtitle cache |
| `corpus_ids.json` | `python3 tools/sync_parroto_corpus.py` | Course ID order consumed by `tools/fetch_youtube_corpus.py` |
| `anki_deck.json` | `python3 tools/build_anki_deck.py` | Vocabulary deck built from local dictionaries in `data/dict_src/` |

`dict_src/` holds third-party dictionary exports and is also excluded. Only the code and
documentation are published here; subtitle/caption text remains on the local machine.

For a quick run without the full sync, set `VIDEO_IDS` in `server/app.py` to a small list of
public YouTube IDs that have English CC subtitles; the server downloads and aligns them on demand.
