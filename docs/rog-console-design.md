# ROG Command Center redesign

- Local graphite/red/cyan ROG-inspired theme, leaving other Hail tabs unchanged.
- Console: live observed CPU and GPU frequency, RAM use, battery, thermal state, display rate, native mode controls, clock capability scan.
- Battery: existing charging policy, qualification and recovery UI; notification/Quick Settings entry continues to open Battery.
- Accessories: Armoury Crate, Game Genie, AirTrigger, RGB/cooler, AniMe Vision and Mobile Manager.
- Diagnostics: retained live sample charts with gaps for missing values, hardware discovery, read-only inventory. No simulated statistics.
- Clock scan uses bounded read-only shell calls and preserves identity. No direct clock/voltage/thermal writes, even with root. Shell writability alone cannot qualify overclocking. Native X Mode and Armoury Crate are the supported performance path. True overclocking requires device-specific support and verification; stock clock changes are not overclocking.

Reference: https://rog-forum.asus.com/t5/rog-connect/rog-phone-9-series-quick-guide/td-p/1102658 and https://rog-forum.asus.com/t5/faqs-rog-phones/phone-rog-phone-how-do-i-quickly-apply-and-switch-system-modes/ta-p/1089893 .
