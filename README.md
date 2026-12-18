# Gadgetbridge Cloud

Gadgetbridge Cloud 是基于 [Gadgetbridge](https://gadgetbridge.org/) 的独立 Android 版本，提供手表锻炼记录的 FIT 导出，以及可选的 Google Drive 全量和增量备份。它不是官方 Gadgetbridge 应用。

**[下载 Android 安装包](https://github.com/huiwu2068/Gadgetbridge-Cloud/releases)**：打开对应版本，在 **Assets** 下载 `.apk`。首次安装可以直接使用。若正在使用官方 Gadgetbridge，请先保留原应用并导出本地 ZIP 备份；两个应用不能互相覆盖安装。

Gadgetbridge Cloud is an independent Android build of Gadgetbridge with workout FIT export and optional full and incremental Google Drive backups. **[Download the Android APK](https://github.com/huiwu2068/Gadgetbridge-Cloud/releases)** under **Assets**. It installs separately from the official app; back up existing data before migrating.

[修改记录 / Release notes](DRIVE-RELEASE-NOTES.md) · [隐私政策 / Privacy policy](https://huiwu2068.github.io/Gadgetbridge-Cloud/privacy.html)

## 安装与备份常见问题

- **从官方 Gadgetbridge 迁移：** 在旧应用里用「导出 ZIP」保存本地备份，再导入到尚未保存记录的 Gadgetbridge Cloud。导入会覆盖接收应用的数据，不会合并。确认新应用能看到旧记录并连接手表后，再考虑移除旧应用。[原版备份和导入说明](https://gadgetbridge.org/internals/development/data-management/#importing-data)
- **开启 Google Drive 定时备份：** 在自动化设置中开启「自动导出数据库」并设定间隔，再在 Google Drive 设置中开启「定时分析备份」。「立即上传全量备份 ZIP」只上传一次，不会开启定时任务。
- **两种 ZIP 不通用：** Drive 的全量／增量 ZIP 用于备份和分析已保存在手机里的健康数据、锻炼和配套文件。迁移请使用应用的本地「导出 ZIP」，不要在「导入 ZIP」里选 Drive 分析备份。

**Migration and scheduled backups:** Import a local ZIP only into an empty installation; importing replaces existing data. For scheduled Drive backups, enable automatic database export, set a non-zero interval, and turn on scheduled analysis backup in the Drive settings. A manual full upload does not enable scheduling. Drive analysis backups are not local migration ZIPs.

---

## Upstream Gadgetbridge

The links below refer to the original Gadgetbridge project, not the Gadgetbridge Cloud download.

Gadgetbridge is hosted on [codeberg.org](https://codeberg.org/Freeyourgadget/Gadgetbridge/).


Gadgetbridge
============

Gadgetbridge is an Android application which will allow you to use your
Bluetooth gadgets (mostly wearables like smart watches, but many more) without the vendor's closed source application
and without the need to create an account and transmit any of your data to the
vendor's servers.

[Homepage](https://gadgetbridge.org) - [Blog](https://blog.freeyourgadget.org) - <a rel="me" href="https://social.anoxinon.de/@gadgetbridge">Mastodon</a>

[![Donate](https://liberapay.com/assets/widgets/donate.svg)](https://liberapay.com/Gadgetbridge/donate)


[![Translate](https://hosted.weblate.org/widgets/freeyourgadget/-/gadgetbridge/svg-badge.svg)](https://hosted.weblate.org/projects/freeyourgadget/gadgetbridge)

## Download

<a href="https://f-droid.org/app/nodomain.freeyourgadget.gadgetbridge">
    <img alt="Get it on F-Droid" src="https://gadgetbridge.org/assets/static/get-it-on-fdroid.png" height="60">
</a>

<a href="https://apt.izzysoft.de/fdroid/index/apk/nodomain.freeyourgadget.gadgetbridge">
    <img alt="Get it on IzzyOnDroid" src="https://gitlab.com/IzzyOnDroid/repo/-/raw/master/assets/IzzyOnDroidButtonGreyBorder_nofont.png" height="60">
</a>

<a href="https://codeberg.org/Freeyourgadget/Gadgetbridge/releases/">
    <img alt="Get it on Codeberg" src="https://get-it-on.codeberg.org/get-it-on-white-on-black.png" height="60">
</a>
<br><br>

[<img src="https://shields.rbtlog.dev/simple/nodomain.freeyourgadget.gadgetbridge" alt="RB Status">](https://shields.rbtlog.dev/nodomain.freeyourgadget.gadgetbridge)

- [Nightly releases](https://freeyourgadget.codeberg.page/fdroid/repo?fingerprint=CD381ECCC465AB324E21BCC335895615E07E70EE11E9FD1DF3C020C5194F00B2)
    - Nightly releases are updated more frequently and may be less stable than standard releases, and they are distributed by our F-Droid repository unlike standard releases.
- [List of changes](https://codeberg.org/Freeyourgadget/Gadgetbridge/src/master/CHANGELOG.md)

## Supported Devices

Please see the [Gadgets](https://gadgetbridge.org/gadgets/) page on the website for a complete list of supported devices.

## Features

Please see the [Features](https://gadgetbridge.org/basics/features/) page on the website.

## Authors

### Core Team (in order of first code contribution)

* Andreas Shimokawa
* Daniele Gobbetti
* José Rebelo
* Arjan Schrijver

### Former Core Contributors (currently inactive)

* Carsten Pfeiffer
* Petr Vaněk

### Additional contributors
* João Paulo Barraca (HPlus)
* Vitaly Svyastyn (NO.1 F1)
* Sami Alaoui (Teclast H30)
* "ladbsoft" (XWatch)
* Sebastian Kranz (ZeTime)
* Vadim Kaushan (ID115)
* "maxirnilian" (Lenovo Watch 9)
* "ksiwczynski", "mkusnierz", "mamutcho" (Lenovo Watch X Plus)
* Andreas Böhler (Casio)
* Jean-François Greffier (Mi Scale 2)
* Johannes Schmitt (BFH-16)
* Lukas Schwichtenberg (Makibes HR3)
* Daniel Dakhno (Fossil Q Hybrid, Fossil Hybrid HR)
* Gordon Williams (Bangle.js)
* Pavel Elagin (JYou Y5)
* Taavi Eomäe (iTag)
* Erik Bloß (TLW64)
* Yukai Li (Lefun)

## Contribute

See CONTRIBUTING.md for the contribution policy of Gadgetbridge.

Contributions are welcome, be it feedback, bug reports, documentation, translation, research or code. Feel free to work
on any of the open [issues](https://codeberg.org/Freeyourgadget/Gadgetbridge/issues);
just leave a comment that you're working on one to avoid duplicated work.

[Developer documentation](https://gadgetbridge.org/internals/development/project-overview/) - [Support for a new Device](https://gadgetbridge.org/internals/topics/support/) - [New Device Tutorial](https://gadgetbridge.org/internals/development/new-gadget/)

Translations can be contributed via https://hosted.weblate.org/projects/freeyourgadget/gadgetbridge/

## Community

If you would like to get in touch with other Gadgetbridge users and developers outside of Codeberg, you can do so via:
* Matrix: [`#gadgetbridge:matrix.org`](https://matrix.to/#/#gadgetbridge:matrix.org)

## Do you have further questions or feedback?

Feel free to open an issue on our issue tracker, but please:
- do not use the issue tracker as a forum, do not ask for ETAs and read the issue conversation before posting
- use the search functionality to ensure that your question wasn't already answered. Don't forget to check the **closed** issues as well!
- remember that this is a community project, people are contributing in their free time because they like doing so: don't take the fun away! Be kind and constructive.
- Do not ask for help regarding your own projects, unless they are Gadgetbridge related

## Having problems?

1. Open Gadgetbridge's settings and check the option to write log files
2. Reproduce the problem you encountered
3. Check the logfile at /sdcard/Android/data/nodomain.freeyourgadget.gadgetbridge/files/gadgetbridge.log
4. File an issue at https://codeberg.org/Freeyourgadget/Gadgetbridge/issues/new/choose and possibly provide the logfile

Alternatively you may use the standard logcat functionality to access the log.

## Code Licenses

* Gadgetbridge is licensed under the [AGPLv3](LICENSE)
* Files in app/src/main/java/net/osmand/ and app/src/main/aidl/net/osmand/ are taken from the [OsmAnd](https://osmand.net/) project, licensed under the GPLv3 by OsmAnd BV
* Files in app/src/main/java/net/e175/klaus/solarpositioning are taken from the [klausbrunner/solarpositioning](https://github.com/klausbrunner/solarpositioning) project, licensed under the MIT license by Klaus A. Brunner
* Files in app/src/main/java/org/bouncycastle are taken from the [Bouncy Castle](https://www.bouncycastle.org/java.html) project, licensed under the MIT license by The Legion of the Bouncy Castle Inc.
* Files in app/src/main/java/com/android/nQuant are taken from the [nQuant.android](https://github.com/mcychan/nQuant.android/) project, licensed under the Apache license by Miller Cy Chan
* Files in app/src/main/java/lineageos/ are taken from the [LineageOS](https://lineageos.org/) platform (formerly CyanogenMod), licensed under the Apache license by The CyanogenMod Project and LineageOS contributors
* Files in app/src/main/java/org/concentus are taken from the [Concentus](https://github.com/lostromb/concentus) project, licensed under the BSD-3 license by various holding parties
* Files in GBDaoGenerator/src/de/greenrobot are taken from the [greenDAO](https://codeberg.org/Freeyourgadget/greenDAO) project (Gadgetbridge's fork), licensed under the GPLv3 by Markus Junginger, greenrobot
* File app/src/main/java/nodomain/freeyourgadget/gadgetbridge/util/SearchPreferenceHighlighter.java is taken from [SearchPreference](https://github.com/ByteHamster/SearchPreference), licensed under the MIT license by ByteHamster
