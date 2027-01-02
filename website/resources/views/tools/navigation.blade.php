<nav class="hub-navigation" aria-label="Repack tools">
    @foreach ([
        'tools'=>'The toolkit',
        'tools.calculator'=>'Enchant calculator',
        'tools.commands'=>'All commands',
        'tools.atlas'=>'Instance atlas',
        'tools.planner'=>'Party & synergy',
        'tools.classes'=>'Class explorer'
    ] as $name => $label)
        <a href="{{ route($name) }}" @if(request()->routeIs($name)) aria-current="page" @endif>{{ $label }}</a>
    @endforeach
</nav>
