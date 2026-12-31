<p align="center">
  <img src="docs/ikon.png" width="140" alt="Ikon Lembar Plus">
</p>

<h1 align="center">Lembar Plus</h1>

<p align="center">Aplikasi Android untuk membaca komik, manga, dan manhwa, dengan dukungan ekstensi.</p>

<p align="center">
  <a href="https://github.com/kingbit11/Lembar-Plus/actions/workflows/build.yml"><img src="https://github.com/kingbit11/Lembar-Plus/actions/workflows/build.yml/badge.svg" alt="Status build"></a>
  <img src="https://img.shields.io/badge/Android-8.0%2B-3DDC84?logo=android&logoColor=white" alt="Android 8.0+">
  <img src="https://img.shields.io/badge/Kotlin-Jetpack%20Compose-7F52FF?logo=kotlin&logoColor=white" alt="Kotlin dan Jetpack Compose">
  <img src="https://img.shields.io/badge/Ekstensi-lib%201.6-0F6E63" alt="Ekstensi lib 1.6">
  <img src="https://img.shields.io/badge/Lisensi-GPL%203.0-blue" alt="Lisensi GPL 3.0">
</p>

<p align="center">
</p>

## Apa itu Lembar Plus?

Lembar Plus adalah pembaca komik yang dibangun dari kode sumber terbuka [Mihon](https://github.com/mihonapp/mihon), dengan nama, ikon, warna, dan sebagian tampilan yang baru. Simpan komik favorit di Pustaka, ikuti chapter terbarunya, lalu baca online atau offline.

Lembar Plus **tidak menyediakan komik** dan tidak membawa ekstensi atau toko ekstensi bawaan.

## Fitur

- **5 rekomendasi** di Pustaka yang bisa digeser dan berganti otomatis.
- **Pustaka** dengan kategori, pencarian, filter, dan pengurutan.
- **Pembaruan** chapter baru dan **Riwayat** bacaan.
- **Pembaca fleksibel**: geser ke kiri atau kanan, vertikal, dan gaya webtoon.
- **Unduh chapter** untuk dibaca tanpa internet.
- **Ekstensi** (lib 1.6) dan **Sumber lokal** untuk file milikmu sendiri.
- **WebView** bawaan untuk menyelesaikan cek robot dari situs.
- **Cadangkan dan pulihkan** data.
- **Tampilan baru**: warna nila dan kuning, menu Lainnya berbentuk petak, daftar dan pengaturan berbentuk kartu, chapter baru digabung per judul, dan ikon baru.

## Dukungan anime (sedang dikerjakan)

Dukungan anime dari [Animiru](https://github.com/animiruorg/Animiru) digabung bertahap. Saat ini baru **API sumber anime** yang terpasang, jadi **anime belum bisa ditonton**. Tahap berikutnya: database, pemuat ekstensi, layar, dan pemutar video.

## Menu aplikasi

| Menu | Isi |
| --- | --- |
| Pustaka | Komik yang kamu simpan dan banner rekomendasi |
| Pembaruan | Chapter terbaru dari komik di Pustaka |
| Riwayat | Komik yang terakhir dibaca |
| Jelajahi | Sumber, ekstensi, dan migrasi |
| Lainnya | Antrean unduhan, kategori, statistik, dan pengaturan |

## Memasang aplikasi

1. Buka tab [Actions](https://github.com/kingbit11/Lembar-Plus/actions) (perlu login GitHub), pilih build bercentang hijau.
2. Unduh `lembar-plus-apk` di bagian Artifacts, lalu ekstrak.
3. Pasang APK universal. Jika pemasangan ditolak karena tanda tangan berbeda, cadangkan data lalu hapus versi lama.

## Cara memakai

1. **Pasang ekstensi** atau siapkan file lokal (lihat di bawah).
2. Buka **Jelajahi > Sumber**, pilih sumber, lalu cari komik.
3. Buka komik dan tambahkan ke **Pustaka**.
4. Ketuk chapter untuk membaca, atau unduh untuk dibaca nanti.
5. Ketuk banner rekomendasi untuk membuka komiknya.

Banner berisi sampai 5 judul dari maksimal 5 ekstensi acak, tidak menyertakan ekstensi 18+, dan baru muncul jika Pustaka sudah berisi.

## Memasang ekstensi

1. Buka **Jelajahi > Ekstensi**, ketuk ikon **Tempat ekstensi**.
2. Ketuk **Tambah**, tempel URL toko ekstensi, lalu konfirmasi.
3. Kembali ke tab **Ekstensi**, ketuk **Pasang** pada ekstensi yang diinginkan.
4. Ketuk **Percaya** hanya jika kamu yakin dengan pembuatnya.
5. Sumbernya muncul di tab **Sumber**.

Hanya ekstensi **lib 1.6** yang didukung. Contoh untuk pemilik server [Kavita](https://www.kavitareader.com):

```
https://raw.githubusercontent.com/Kareadita/tach-extension/repo/index.min.json
```

### Tanpa ekstensi

Taruh file di `local/Judul Komik/Chapter 1.cbz` di dalam folder penyimpanan Lembar Plus, lalu buka **Sumber lokal**.

## Masalah umum

- **Sumber minta cek robot:** buka sumbernya lewat **Buka dalam WebView**, selesaikan cek, lalu muat ulang.
- **Ekstensi tidak muncul atau tidak bisa dimuat:** pastikan versinya lib 1.6 dan cek filter bahasa.
- **Cadangan:** Lainnya > Pengaturan > Data dan penyimpanan > Buat cadangan.

## Kredit dan lisensi

- Dikelola oleh [kingbit11](https://github.com/kingbit11).
- Berbasis [Mihon](https://github.com/mihonapp/mihon) (Apache 2.0, lihat [LICENSE-APACHE](LICENSE-APACHE)).
- Bagian anime dari [Animiru](https://github.com/animiruorg/Animiru) (GPL-3.0).
- Aplikasi gabungan ini dibagikan dengan [GPL-3.0](LICENSE). Lihat [NOTICE](NOTICE).

Lembar Plus tidak berafiliasi dengan Mihon, Animiru, atau penyedia konten mana pun. Gunakan hanya sumber yang berhak kamu akses.
