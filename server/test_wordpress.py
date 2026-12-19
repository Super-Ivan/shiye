"""WordPress 的 RSS 没有显式分页时，只在可信形态下推导下一页。"""
import unittest

import feeds


BASE = 'https://example.org/blog/feed/'


def rss(page=BASE, *, generator='https://wordpress.org/?v=6.4.2', links='', item=True):
    return (f'<rss version="2.0" xmlns:atom="http://www.w3.org/2005/Atom"><channel>'
            f'<generator>{generator}</generator><atom:link rel="self" href="{page}"/>'
            + links + ('<item><title>Post</title><guid>post</guid></item>' if item else '')
            + '</channel></rss>').encode()


class WordPress(unittest.TestCase):
    def test_follow_confirmed_older_page(self):
        for base in (BASE, 'https://example.org/feed/'):
            second = base + '?paged=2'
            self.assertEqual(feeds.archive_link(rss(base), base), second)
            self.assertEqual(feeds.archive_link(rss(second), second), base + '?paged=3')

    def test_explicit_pagination_wins(self):
        for href, expected in (('/older', 'https://example.org/older'), ('//other.example.org/', '')):
            data = rss(links=f'<atom:link rel="next" href="{href}"/>')
            self.assertEqual(feeds.archive_link(data, BASE), expected)

    def test_require_generator_matching_self_and_items(self):
        for data in (rss(generator='https://wordpress.org.example.org/?v=6.4.2'),
                     rss(generator='WordPress theme'), rss(item=False),
                     rss('https://other.example.org/feed/'), rss(BASE+'?paged=2'),
                     rss(links=f'<atom:link rel="self" href="{BASE}"/>'),
                     rss().replace(b'rel="self"', b'rel="alternate"')):
            self.assertFalse(feeds.archive_link(data, BASE))

    def test_reject_other_paths_schemes_and_parameters(self):
        for page in ('http://example.org/feed/', 'https://example.org/other-feed/',
                     'https://example.org/../feed/', 'https://example.org:8443/feed/',
                     BASE+'?page=2', BASE+'?paged=0', BASE+'?paged=01', BASE+'?paged=2%20',
                     BASE+'?paged=2&amp;other=1', BASE+'?paged='+'1'*100, BASE+'#anchor'):
            with self.subTest(page=page):
                self.assertFalse(feeds.archive_link(rss(page), page.replace('&amp;', '&')))
