import yt_dlp
import sys
import os

# Global state tracker so the UI knows which file is currently active
UI_STATE = {'current_file': None}

def clear_screen():
    """Clears the console for a cleaner UI."""
    os.system('cls' if os.name == 'nt' else 'clear')

def clean_progress_bar(d):
    """Custom hook that creates a clean, 1-line dashboard UI."""
    filename = os.path.basename(d.get('filename', 'Unknown'))
    if len(filename) > 35:
        filename = filename[:32] + "..."
        
    index = d.get('playlist_index')
    count = d.get('playlist_count')
    tracker = f"[{index}/{count}] " if index and count else ""

    if d['status'] == 'downloading':
        # If the script detects a NEW file starting, it finalizes the old one on a new line
        if UI_STATE['current_file'] != filename:
            if UI_STATE['current_file'] is not None:
                sys.stdout.write(f"\r✅ Processed: {UI_STATE['current_file']}".ljust(100) + "\n")
            UI_STATE['current_file'] = filename
        
        percent = d.get('_percent_str', '0.0%').strip()
        speed = d.get('_speed_str', '0B/s').strip()
        eta = d.get('_eta_str', '00:00').strip()
        
        # Overwrites the current line continuously 
        msg = f"\r▶️ {tracker}{filename} | Progress: {percent} | Speed: {speed} | ETA: {eta}"
        sys.stdout.write(msg.ljust(100))
        sys.stdout.flush()
        
    elif d['status'] == 'finished':
        # Overwrites the progress bar with a converting status on the SAME line
        msg = f"\r⏳ {tracker}{filename} | Extracting/Converting (GPU Accelerated)..."
        sys.stdout.write(msg.ljust(100))
        sys.stdout.flush()

def download_youtube_content():
    UI_STATE['current_file'] = None
    clear_screen()
    print("==================================================")
    print("             YouTube Downloader (v2.0)            ")
    print("==================================================\n")
    
    # 1. Choose Scope
    print("[Step 1] What would you like to download?")
    print("1. Single Video")
    print("2. Playlist")
    print("3. Entire Channel")
    dl_type = input("\nSelection (1-3): ").strip()
    
    if dl_type not in ['1', '2', '3']:
        print("\nInvalid choice. Exiting.")
        sys.exit(1)

    url = input("\nEnter the YouTube URL: ").strip()

    # 2. Channel Tab Logic
    if dl_type == '3':
        clear_screen()
        print(f"URL: {url}\n")
        print("[Channel Options] Which section?")
        print("1. Everything  |  2. Videos  |  3. Shorts  |  4. Live  |  5. Releases")
        tab_choice = input("\nSelection (1-5): ").strip()
        
        url = url.rstrip('/')
        for tab in ['/videos', '/shorts', '/streams', '/releases', '/live']:
            if url.lower().endswith(tab): url = url[:-len(tab)]

        tabs = {'2': '/videos', '3': '/shorts', '4': '/streams', '5': '/releases'}
        url += tabs.get(tab_choice, "")

    # 3. Choose Format
    clear_screen()
    print(f"Target URL: {url}\n")
    print("[Step 2] Choose Format:")
    print("1. MP3 (Audio only)")
    print("2. MP4 (Video + Audio)")
    format_choice = input("\nSelection (1-2): ").strip()

    # 4. Choose Quality Tier
    clear_screen()
    print("[Step 3] Choose Quality:")
    print("1. Lowest (Save Space/Data)")
    print("2. Median (Standard HD / 192kbps)")
    print("3. Highest (Best Available / 320kbps)")
    quality_choice = input("\nSelection (1-3): ").strip()

    # --- Setup Downloads Folder ---
    system_downloads = os.path.join(os.path.expanduser('~'), 'Downloads')

    # --- Core Configuration Setup ---
    ydl_opts = {
        'ffmpeg_location': os.path.dirname(os.path.abspath(__file__)),
        'ignoreerrors': True,
        'quiet': True,
        'noprogress': True,
        'no_warnings': True,
        'progress_hooks': [clean_progress_bar],
        'merge_output_format': 'mp4' if format_choice == '2' else None,
        
        # Windows Compatibility Fixes
        'windowsfilenames': True,
        'paths': {'home': system_downloads},
        
        # YouTube now needs a JavaScript runtime to unlock all formats.
        # yt-dlp only enables Deno by default, so Node.js is enabled here too.
        'js_runtimes': {'deno': {}, 'node': {}},

        # Anti-Ban / Cooldown Logic
        'sleep_interval': 5,          
        'max_sleep_interval': 15,     
        'sleep_interval_requests': 1, 
    }

    # Set File Path Templates
    if dl_type == '1':
        ydl_opts['noplaylist'] = True
        ydl_opts['outtmpl'] = os.path.join('Single_Videos', '%(title)s.%(ext)s')
    else:
        ydl_opts['noplaylist'] = False
        ydl_opts['outtmpl'] = os.path.join('%(uploader)s', '%(playlist_title)s', '%(title)s.%(ext)s')

    # --- MP3 Logic ---
    if format_choice == '1':
        bitrates = {'1': '96', '2': '192', '3': '320'}
        selected_bitrate = bitrates.get(quality_choice, '192')
        ydl_opts.update({
            'format': 'bestaudio/best',
            'postprocessors': [{
                'key': 'FFmpegExtractAudio',
                'preferredcodec': 'mp3',
                'preferredquality': selected_bitrate,
            }],
        })

    # --- MP4 Logic (NVIDIA GPU + Samsung Mobile Fix) ---
    elif format_choice == '2':
        video_formats = {
            '1': 'bestvideo[vcodec^=avc1][height<=360]+bestaudio[acodec^=mp4a]/best[vcodec^=avc1][height<=360]/best',
            '2': 'bestvideo[vcodec^=avc1][height<=720]+bestaudio[acodec^=mp4a]/best[vcodec^=avc1][height<=720]/best',
            '3': 'bestvideo+bestaudio[acodec^=mp4a]/bestvideo+bestaudio/best'
        }
        ydl_opts['format'] = video_formats.get(quality_choice, video_formats['2'])
        
        # Force the MP4 Box
        ydl_opts['postprocessors'] = [{
            'key': 'FFmpegVideoConvertor',
            'preferedformat': 'mp4',
        }]
        
        # GPU CHEAT CODE: HEVC (H.265) for 4K Mobile Editing
        # (yt-dlp expects a dict here; 'default' applies to every FFmpeg step, as before)
        ydl_opts['postprocessor_args'] = {'default': [
            '-c:v', 'hevc_nvenc',  # Uses RTX GPU
            '-preset', 'fast',
            '-pix_fmt', 'yuv420p', # Samsung mobile color space
            '-b:v', '15M'
        ]}

    # --- Execution ---
    clear_screen()
    print("==================================================")
    print("              Download Initiated                  ")
    print("==================================================\n")
    print("Scanning URL and extracting metadata (this may take a moment)...\n")
    
    try:
        with yt_dlp.YoutubeDL(ydl_opts) as ydl:
            retcode = ydl.download([url])

        if UI_STATE['current_file'] is not None:
            sys.stdout.write(f"\r✅ Processed: {UI_STATE['current_file']}".ljust(100) + "\n")

        if retcode == 0:
            print(f"\n🎉 All tasks completed successfully!")
        else:
            # 'ignoreerrors' keeps going past bad items, so report that some were skipped
            print(f"\n⚠️ Finished, but some items failed or were skipped (private, deleted or blocked videos).")
        print(f"📂 Saved to: {system_downloads}")
        input("\nPress Enter to close...")
        sys.exit(0)
    except KeyboardInterrupt:
        print("\n\n⚠️ Cancelled by user.")
        input("\nPress Enter to close...")
        sys.exit(0)
    except Exception as e:
        print(f"\n❌ Error: {e}")
        input("\nPress Enter to close...")
        sys.exit(1)

if __name__ == "__main__":
    download_youtube_content()