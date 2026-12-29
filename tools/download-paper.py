import json,sys,urllib.request as u,hashlib
v=sys.argv[1]; b=json.load(u.urlopen(u.Request(f'https://fill.papermc.io/v3/projects/paper/versions/{v}/builds',headers={'User-Agent':'paper-plugin-dev'})))[0]
d=b['downloads']['server:default']; x=u.urlopen(u.Request(d['url'],headers={'User-Agent':'paper-plugin-dev'})).read()
assert hashlib.sha256(x).hexdigest()==d['checksums']['sha256']; open(f'run/jars/paper-{v}.jar','wb').write(x); print(v,b['id'],b['channel'],len(x))
