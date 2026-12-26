"""Compile cooked Aion 2 widget trees for the native presentation adapters."""

import argparse
from collections import Counter, defaultdict
import csv
import gzip
import hashlib
import json
from pathlib import Path, PurePosixPath


def object_path(reference):
    if isinstance(reference, dict):
        return reference.get('ObjectPath', '')
    return ''


def package_name(path):
    return '/Game/UI/' + path.removesuffix('.json')


class Package:
    def __init__(self, root, name):
        self.name = name
        raw = (root / name).read_bytes()
        self.digest = hashlib.sha256(raw).hexdigest()
        self.objects = json.loads(raw)
        self.prefix = package_name(name) + '.'
        self.slots = defaultdict(list)
        for index, obj in enumerate(self.objects):
            props = obj.get('Properties') or {}
            child = self.index(props.get('Content'))
            parent = self.index(props.get('Parent'))
            if child is not None and parent is not None:
                self.slots[child].append(index)

    def index(self, reference):
        path = object_path(reference)
        if not path.startswith(self.prefix):
            return None
        ordinal = path[len(self.prefix):]
        if not ordinal.isdecimal():
            return None
        index = int(ordinal)
        return index if index < len(self.objects) else None

    def local(self, reference):
        index = self.index(reference)
        return self.objects[index] if index is not None else {}

    def references(self, value):
        if isinstance(value, dict):
            path = object_path(value)
            if path:
                yield path
            for item in value.values():
                yield from self.references(item)
        elif isinstance(value, list):
            for item in value:
                yield from self.references(item)

    def widget(self, row):
        index = int(row['export_index'])
        node = self.objects[index]
        if (node['Name'], node['Type'], node.get('Class', '')) != (
            row['widget_name'], row['widget_type'], row['widget_class']
        ):
            raise ValueError(f'Donor catalogue no longer matches {self.name}:{index}')
        props = node.get('Properties') or {}
        slot = self.index(props.get('Slot'))
        candidates = self.slots.get(index, ())
        if slot not in candidates and len(candidates) == 1:
            slot = candidates[0]
        parent = None
        if slot in candidates:
            parent = self.index(self.objects[slot]['Properties'].get('Parent'))
        return {
            'index': index, 'name': node['Name'], 'type': node['Type'], 'class': node.get('Class'),
            'tree': int(row['tree_index']), 'root': row['root_widget']=='True', 'parent': parent,
            'slot': slot, 'slotCandidates': list(candidates),
            'slotType': self.objects[slot]['Type'] if slot is not None else None,
            'slotProperties': (self.objects[slot].get('Properties') or {}) if slot is not None else None,
            'properties': props, 'template': node.get('Template'),
            'externalRefs': sorted({p for p in self.references(node) if not p.startswith(self.prefix)}),
            'nativeTargets': row['native_widget_targets'],
        }

    def animation(self, obj):
        props = obj.get('Properties') or {}
        scene = self.local(props.get('MovieScene'))
        scene_props = scene.get('Properties') or {}
        by_guid = {row['AnimationGuid']: row for row in props.get('AnimationBindings') or ()
                   if row.get('AnimationGuid')}
        tracks = []
        for binding in scene_props.get('ObjectBindings') or ():
            for reference in binding.get('Tracks') or ():
                track = self.local(reference)
                track_props = track.get('Properties') or {}
                tracks.append({
                    'target': by_guid.get(binding.get('ObjectGuid'), {}).get('WidgetName', binding.get('BindingName')),
                    'guid': binding.get('ObjectGuid'), 'reference': reference,
                    'type': track.get('Type'), 'property': (track_props.get('PropertyBinding') or {}).get('PropertyPath'),
                    'sections': [{'reference': section, 'data': self.local(section).get('Properties')}
                                 for section in track_props.get('Sections') or ()],
                })
        return {
            'name': obj['Name'], 'scene': scene.get('Name'), 'bindings': list(by_guid.values()),
            'range': scene_props.get('PlaybackRange'), 'rate': scene_props.get('DisplayRate'),
            'tracks': tracks, 'globalTracks': [
                {'reference': item, 'type': self.local(item).get('Type'),
                 'properties': self.local(item).get('Properties')}
                for item in scene_props.get('Tracks') or ()
            ],
        }

    def record(self, rows, metadata):
        widgets = [self.widget(row) for row in rows]
        trees = [i for i,obj in enumerate(self.objects) if obj['Type']=='WidgetTree']
        if any(widget['tree'] not in trees for widget in widgets):
            raise ValueError(f'Widget tree references changed for {self.name}')
        return {
            'asset': self.name, 'sha256': self.digest, 'surface': rows[0]['surface'] if rows else None,
            'platform': metadata['platform'],
            'nativeLayouts': rows[0]['native_layouts'].split(';') if rows and rows[0]['native_layouts'] else [],
            'widgets': widgets,
            'trees': {index: self.objects[index].get('Properties') for index in trees},
            'animations': [self.animation(obj) for obj in self.objects if obj['Type']=='WidgetAnimation'],
            'generatedClasses': [
                {'name': obj['Name'], 'type': obj['Type'], 'properties': obj.get('Properties'),
                 'super': obj.get('SuperStruct') or obj.get('Super'), 'class': obj.get('Class'),
                 'functions': obj.get('FuncMap'), 'members': obj.get('ChildProperties')}
                for obj in self.objects
                if 'WidgetBlueprintGeneratedClass' in obj['Type'] or obj['Name'].startswith('Default__')
            ],
            'functions': [obj for obj in self.objects if obj['Type']=='Function'],
            'delegates': [obj for obj in self.objects if obj['Type'].endswith('DelegateBinding')],
        }


def compile_catalogue(donor, catalogue, packages, target):
    with catalogue.open(encoding='utf-8-sig', newline='') as stream:
        grouped = defaultdict(list)
        for row in csv.DictReader(stream):
            grouped[row['export']].append(row)
    with packages.open(encoding='utf-8-sig', newline='') as stream:
        metadata = {row['export']: row for row in csv.DictReader(stream)
                    if row['export'] and (row['export'] in grouped or int(row['widget_tree_count'])>0)}
    if grouped.keys()-metadata.keys():
        raise ValueError('Donor widget exports are missing from the package catalogue')
    summary = Counter()
    groups = Counter()
    properties = Counter()
    with target.open('wb') as dest, gzip.GzipFile(fileobj=dest, mode='wb', mtime=0, filename='') as output:
        for name in sorted(metadata):
            part = PurePosixPath(name)
            if part.is_absolute() or '..' in part.parts:
                raise ValueError(f'Invalid package path {name}')
            record = Package(donor, name).record(grouped[name], metadata[name])
            summary['assets'] += 1
            summary['widgets'] += len(record['widgets'])
            summary['trees'] += len(record['trees'])
            summary['animations'] += len(record['animations'])
            summary['functions'] += len(record['functions'])
            if not record['widgets']:
                summary['emptyAssets'] += 1
            groups[record['platform']] += len(record['widgets'])
            for animation in record['animations']:
                summary['tracks'] += len(animation['tracks'])
                for track in animation['tracks']:
                    properties[track['property'] or track['type'] or 'unresolved'] += 1
            output.write(json.dumps(record, separators=(',', ':'), ensure_ascii=False).encode('utf-8') + b'\n')
    return {'totals':dict(summary), 'widgetsByPlatform':dict(groups), 'animationProperties':dict(properties)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('donor', type=Path)
    parser.add_argument('catalogue', type=Path)
    parser.add_argument('packages', type=Path)
    parser.add_argument('output', type=Path)
    args = parser.parse_args()
    args.output.mkdir(parents=True, exist_ok=True)
    report = compile_catalogue(args.donor, args.catalogue, args.packages, args.output/'widget-trees.jsonl.gz')
    (args.output/'widget-trees-summary.json').write_text(json.dumps(report, indent=2)+'\n', encoding='utf-8')
    print(report['totals'])


if __name__=='__main__':
    main()
