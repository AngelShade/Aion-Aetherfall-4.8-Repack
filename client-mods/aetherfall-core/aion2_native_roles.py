"""Verify native layout semantics that differ from the donor's naming."""

import csv


COMMERCE = {
    'FWindow/FWindow_Trade': ('vendor_dialog', {'search_edit', 'register_item_btn', 'selling_item_list'}),
    'FWindow/FWindow_NPCShop': ('trade_dialog', {'buy_ap_tab', 'buy_again_tab', 'sell_junk'}),
}


def verify_commerce(path):
    found = {name:set() for name, _ in COMMERCE.values()}
    with path.open(encoding='utf-8-sig',newline='') as stream:
        for row in csv.DictReader(stream):
            if row['dialog'] in found and row['layout'].startswith('L10N/enu/'):
                found[row['dialog']].add(row['name'])
    for name, required in COMMERCE.values():
        if not required<=found[name]:
            raise ValueError(f'Active ENU commerce controls differ for {name}: {required-found[name]}')


def matches(asset, native, registry):
    if asset in COMMERCE:
        return native==COMMERCE[asset][0]
    return native in registry
