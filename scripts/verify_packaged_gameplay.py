#!/usr/bin/env python3
"""Rehearse simultaneous executable clients with disposable SQL storage.

Build both JARs first. Requires Java 21, a local database account that can create
a disposable catalog, and port 8080 free. Saves client transcripts and server logs.
"""
import json
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import threading
import time
import uuid

from verify_packaged_client import ANSI, PASSWORD, arguments, login
from verify_packaged_server import ROOT, ServerProcess, drop_catalog, isolated_jar, request


class LiveClient:
    def __init__(self, java, jar, name, output):
        self.name, self.output = name, output
        self.condition = threading.Condition()
        self.text = ''
        self.process = subprocess.Popen([java, '-jar', str(jar), '8080'], stdin=subprocess.PIPE,
                                        stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                        text=True, encoding='utf-8', bufsize=1)
        self.reader = threading.Thread(target=self.read, daemon=True)
        self.reader.start()
        try:
            self.wait('[SIGNED OUT] >>>')
            self.command(login(name), '[SIGNED IN] >>>')
        except Exception:
            self.close()
            raise

    def read(self):
        while True:
            character = self.process.stdout.read(1)
            if not character:
                break
            with self.condition:
                self.text += character
                self.condition.notify_all()

    def mark(self):
        with self.condition:
            return len(self.text)

    def send(self, text):
        self.process.stdin.write(text)
        self.process.stdin.flush()

    def wait(self, expected, after=0, timeout=12):
        deadline = time.monotonic() + timeout
        with self.condition:
            while expected not in ANSI.sub('', self.text[after:]):
                remaining = deadline - time.monotonic()
                if remaining <= 0:
                    raise AssertionError(f'{self.name}: missing {expected!r}; tail: {ANSI.sub("", self.text[-700:])}')
                self.condition.wait(remaining)
            return ANSI.sub('', self.text[after:])

    def command(self, text, expected):
        start = self.mark()
        self.send(text)
        return self.wait(expected, start)

    def open(self, number):
        command = f'observe\n{number}\n' if self.name == 'observer' else f'play\n{number}\n{self.name}\n'
        self.command(command, '[BOARD] >>>')

    def close(self):
        if self.process.poll() is None:
            self.send('quit\n')
            try:
                self.process.wait(timeout=8)
            except subprocess.TimeoutExpired:
                self.process.kill()
                self.process.wait(timeout=5)
        self.reader.join(timeout=3)
        self.process.stdin.close()
        self.process.stdout.close()
        (self.output / f'{self.name}.txt').write_text(self.text)
        assert self.process.returncode == 0, self.name
        assert PASSWORD not in self.text, 'Password leaked'
        assert not any(word in self.text for word in ('Exception', 'authToken', '"gameID"')), self.name


class Rehearsal:
    def __init__(self, java, jar, directory, catalog, clients):
        self.java, self.jar, self.directory, self.catalog = java, jar, directory, catalog
        self.clients = clients
        self.white, self.black, self.observer = clients
        compiler = str(Path(java).with_name('javac'))
        subprocess.run([compiler, '-cp', str(jar), '-d', str(directory),
                        str(ROOT / 'scripts/fixtures/GameplayPositions.java')], check=True, timeout=30)

    def fixture(self, *args):
        result = subprocess.run([self.java, '-cp', os.pathsep.join([str(self.jar), str(self.directory)]),
                                 'GameplayPositions', self.catalog, *args], check=True,
                                capture_output=True, text=True, timeout=15)
        return json.loads(result.stdout)

    def open_all(self, number):
        for client in self.clients:
            client.open(number)

    def disconnect_all(self):
        for client in self.clients:
            client.command('disconnect\n', '[SIGNED IN] >>>')

    def move(self, player, source, target, promotion=None, end=False):
        marks = [client.mark() for client in self.clients]
        suffix = f'{promotion}\n' if promotion else ''
        player.send(f'move\n{source}\n{target}\n{suffix}')
        for client, mark in zip(self.clients, marks):
            client.wait('Game over.' if end else 'Turn:', mark)
            client.wait('[BOARD] >>>', mark)
            if client is not player:
                client.wait(f'from {source} to {target}', mark)

    def basic_and_mate(self, server):
        self.open_all(1)
        self.white.wait('black connected as black.')
        self.white.wait('observer connected as an observer.')
        for client in self.clients:
            text = client.command('help\n', '[BOARD] >>>')
            assert all(command in text for command in ('move', 'resign', 'highlight', 'leave', 'redraw'))
            client.command('redraw\n', '[BOARD] >>>')
            start = client.mark()
            client.command('highlight\ne7\n', '[BOARD] >>>')
            raw = client.text[start:]
            assert raw.count('\x1b[48;5;226m') == 1 and raw.count('\x1b[48;5;46m') == 2
        self.observer.command('move\n', 'Observers cannot make moves.')
        self.observer.command('resign\n', 'Observers cannot resign.')
        self.black.command('move\n', 'It is not your turn.')
        self.white.command('move\ne2\ne5\n', 'Move is not legal')

        # A server event arrives while the observer has typed only part of a command.
        self.observer.send('red')
        self.move(self.white, 'f2', 'f3')
        self.observer.command('raw\n', '[BOARD] >>>')
        self.move(self.black, 'e7', 'e5')
        server.restart()
        for client in self.clients:
            client.wait('Please reconnect.')
            text = client.command('reconnect\n', '[BOARD] >>>')
            assert 'Turn: white.' in text
        saved = self.fixture('read', '1')['game']
        assert saved['board']['squares'][2][5]['type'] == 'PAWN'
        assert saved['board']['squares'][4][4]['type'] == 'PAWN'
        self.move(self.white, 'g2', 'g4')
        self.move(self.black, 'd8', 'h4', end=True)
        for client in self.clients:
            client.wait('white (white) is in checkmate.')
        self.white.command('move\n', 'The game is over.')
        assert self.fixture('read', '1')['game']['gameOver']
        self.disconnect_all()
        print('PASS: three live clients, both perspectives, help/highlights, invalid actions, partial input, restart, checkmate')

    def promotions(self):
        for color in ('white', 'black'):
            for piece in ('queen', 'rook', 'bishop', 'knight'):
                game_id = self.fixture(color, f'{color}-{piece}')
                self.open_all(game_id)
                player = self.white if color == 'white' else self.black
                start, end = ('a7', 'a8') if color == 'white' else ('a2', 'a1')
                self.move(player, start, end, piece)
                saved = self.fixture('read', str(game_id))['game']
                square = saved['board']['squares'][int(end[1]) - 1][0]
                assert square == {'pieceColor': color.upper(), 'type': piece.upper()}
                if piece in ('queen', 'rook'):
                    for client in self.clients:
                        client.wait('is in check.')
                self.disconnect_all()
        print('PASS: all four promotions in both orientations; check notifications and persisted promoted pieces')

    def stalemate_and_resign(self, server):
        game_id = self.fixture('stalemate', 'Stalemate')
        self.open_all(game_id)
        self.move(self.white, 'd6', 'c7', end=True)
        for client in self.clients:
            client.wait('black (black) is in stalemate.')
        self.black.command('move\n', 'The game is over.')
        assert self.fixture('read', str(game_id))['game']['gameOver']
        self.disconnect_all()

        game_id = self.fixture('white', 'Resignation and leave')
        self.open_all(game_id)
        self.black.command('resign\nno\n', 'Resignation cancelled.')
        assert not self.fixture('read', str(game_id))['game']['gameOver']
        self.black.command('resign\nyes\n', 'black resigned. Game over.')
        for client in self.clients:
            client.wait('black resigned. Game over.')
            client.command('redraw\n', 'Game over.')
        self.white.command('move\n', 'The game is over.')
        self.black.command('leave\n', '[SIGNED IN] >>>')
        self.white.wait('black left the game.')
        self.black.open(game_id)
        self.white.command('leave\n', '[SIGNED IN] >>>')
        self.black.wait('white left the game.')
        self.observer.command('leave\n', '[SIGNED IN] >>>')
        self.black.wait('observer left the game.')
        saved = self.fixture('read', str(game_id))
        assert saved.get('whiteUsername') is None and saved['blackUsername'] == 'black'
        assert saved['game']['gameOver']
        server.restart()
        self.black.wait('Please reconnect.')
        self.black.command('reconnect\n', '[BOARD] >>>')
        self.black.command('move\n', 'The game is over.')
        self.black.command('leave\n', '[SIGNED IN] >>>')
        print('PASS: stalemate, confirmed/cancelled resignation, leave/rejoin, observer departure, durable game over')


def main():
    args = arguments()
    java_home = os.environ.get('JAVA_HOME')
    java = str(Path(java_home) / 'bin/java') if java_home else shutil.which('java')
    if not java:
        raise RuntimeError('Java 21 is required')
    for path in (args.client_jar, args.server_jar, args.config):
        if not path.is_file():
            raise FileNotFoundError('Build both JARs and create local db.properties first')
    args.output.mkdir(parents=True, exist_ok=False)
    catalog = 'chess_package_' + uuid.uuid4().hex
    with tempfile.TemporaryDirectory(prefix='chess-gameplay-package-') as temporary:
        directory = Path(temporary)
        jar = directory / 'server.jar'
        isolated_jar(args.server_jar, args.config, jar, catalog)
        server = ServerProcess(java, jar, directory)
        clients = []
        try:
            server.start()
            for name in ('white', 'black', 'observer'):
                token = request('POST', '/user', body={'username': name, 'password': PASSWORD,
                                                      'email': name + '@example.test'})['authToken']
            request('POST', '/game', body={'gameName': 'Live match'}, token=token)
            for name in ('white', 'black', 'observer'):
                clients.append(LiveClient(java, args.client_jar.resolve(), name, args.output))
            rehearsal = Rehearsal(java, jar, directory, catalog, clients)
            rehearsal.basic_and_mate(server)
            rehearsal.promotions()
            rehearsal.stalemate_and_resign(server)
        finally:
            try:
                failures = []
                for client in clients:
                    try:
                        client.close()
                    except Exception as error:
                        failures.append(error)
                if failures:
                    raise failures[0]
            finally:
                server.stop()
                for log in directory.glob('server-*.log'):
                    shutil.copy2(log, args.output / log.name)
                drop_catalog(java, jar, directory, catalog)
        for log in args.output.glob('server-*.log'):
            assert not any(word in log.read_text() for word in ('ERROR', 'Exception')), log.name
    (args.output / 'result.txt').write_text('PASS: all packaged gameplay checks; disposable catalog removed.\n')
    print('PASS: server logs clean; disposable catalog removed')


if __name__ == '__main__':
    main()
